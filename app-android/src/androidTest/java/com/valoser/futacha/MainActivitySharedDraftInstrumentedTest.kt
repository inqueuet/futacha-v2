@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.mode.ExperienceProfile
import com.valoser.futacha.shared.model.BoardSummary
import com.valoser.futacha.shared.model.ThreadHistoryEntry
import com.valoser.futacha.shared.state.createPlatformStateStorage
import com.valoser.futacha.shared.ui.board.IncomingSharedAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.*
import org.junit.Assert.*

/** Real MainActivity, mock tutorial thread/editor, and foreign-task content share. Never sends a post. */
class MainActivitySharedDraftInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val sender = ExternalTaskSenderFixture(instrumentation)
    private lateinit var app: FutachaApplication
    private lateinit var original: MainActivity
    private lateinit var originalLaunchIntent: Intent
    private lateinit var profile: ExperienceProfile
    private var passwordHash: String? = null
    private lateinit var tutorial: BoardSummary
    private var history = emptyList<ThreadHistoryEntry>()
    private var preferences = emptyMap<String, String>()
    private var capturedState = false
    private val previousAttachment = IncomingSharedAttachment.pending.value
    private var uri: Uri? = null
    private val mains = CopyOnWriteArrayList<MainActivity>()
    private val resumed = AtomicReference<MainActivity?>()
    private val stopped = AtomicBoolean()
    private val marker = "M66 keep this unsent draft"
    private val password = "audit-m66-lock"
    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) { if (activity is MainActivity) mains += activity }
        override fun onActivityResumed(activity: Activity) { if (activity is MainActivity) resumed.set(activity) }
        override fun onActivityPaused(activity: Activity) { if (activity is MainActivity) resumed.compareAndSet(activity, null) }
        override fun onActivityStarted(activity: Activity) {}
        override fun onActivityStopped(activity: Activity) { if (::original.isInitialized && activity === original) stopped.set(true) }
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }
    @Before fun prepare() {
        app = ApplicationProvider.getApplicationContext()
        original = rule.activity; resumed.set(original)
        originalLaunchIntent = Intent(original.intent)
        app.registerActivityLifecycleCallbacks(lifecycle)
        profile = app.experienceProfileStore.readActiveProfile()
        runBlocking {
            app.compatibilityStore.ensureInitialized()
            passwordHash = app.appStateStore.appLockPasswordHash.first()
            // 12-4: on a freshly cleared install the screen's own seed (a LaunchedEffect) has not run yet, and the
            // Compose rule holds the clock, so read the boards only after the app's own defaults are in. seedIfEmpty
            // writes nothing when boards already exist, so registrations are still never rewritten.
            app.appStateStore.seedIfEmpty(
                com.valoser.futacha.shared.state.AppStateSeedDefaults(
                    boards = com.valoser.futacha.shared.ui.board.boards.mockBoardSummaries,
                    history = com.valoser.futacha.shared.ui.board.boards.mockThreadHistory
                )
            )
            tutorial = requireNotNull(app.appStateStore.boards.first().firstOrNull { it.url.contains("example.com/t/") }) {
                "The owned AVD needs the bundled local tutorial board; this test never rewrites board registrations"
            }
            history = app.appStateStore.history.first()
            preferences = app.compatibilityStore.preferences.first().filterKeys { it.startsWith("compat.ftutter.") }
            capturedState = true
            app.appStateStore.clearAppLockPassword()
            app.compatibilityStore.savePreferences(preferences.keys.associateWith<String, String?> { null } +
                mapOf("compat.ftutter.deleteKey" to "auditm66"))
        }
        switchProfile(ExperienceProfile.FTUTTER)
        previousAttachment?.let(IncomingSharedAttachment::consume)
    }
    private fun switchProfile(next: ExperienceProfile) {
        val store = app.experienceProfileStore
        if (store.readActiveProfile() == next) return
        kotlinx.coroutines.runBlocking { store.readJournal()?.let { store.completeSwitch(it) } }
        kotlinx.coroutines.runBlocking { store.completeSwitch(store.persistRequestedProfile(store.beginSwitch(store.readActiveProfile(), next))) }
    }
    @After fun cleanup() {
        if (!::app.isInitialized) return
        try {
            instrumentation.runOnMainSync {
                // The Compose rule's ActivityScenario also matches lifecycle by launch Intent.
                // Restore only during teardown, after the share/lock/Back assertions are over.
                if (::original.isInitialized && !original.isDestroyed) original.intent = Intent(originalLaunchIntent)
                mains.filterNot { it.isDestroyed }.forEach { it.finish() }
                if (::original.isInitialized && !original.isDestroyed) original.finish()
            }
            awaitPlatform("Every Main created by this test must finish") {
                (!::original.isInitialized || original.isDestroyed) && mains.all { it.isDestroyed }
            }
        } finally {
            try { sender.close() } finally {
                app.unregisterActivityLifecycleCallbacks(lifecycle)
                uri?.let { app.contentResolver.delete(it, null, null) }
                IncomingSharedAttachment.pending.value?.let(IncomingSharedAttachment::consume)
                previousAttachment?.let(IncomingSharedAttachment::offer)
                if (capturedState) runBlocking(Dispatchers.IO) {
                    val current = app.compatibilityStore.preferences.first().keys.filter { it.startsWith("compat.ftutter.") }
                    app.compatibilityStore.savePreferences(current.associateWith<String, String?> { null } + preferences)
                    app.appStateStore.setHistory(history)
                    createPlatformStateStorage(app).updateAppLockPasswordHash(passwordHash.orEmpty())
                }
                if (capturedState) switchProfile(profile)
            }
        }
    }
    private fun awaitTag(tag: String) = rule.waitUntil(20_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun openDraft() {
        awaitTag("ftutter-board-row")
        rule.onNode(hasTestTag("ftutter-board-row") and (hasText(tutorial.name) or hasAnyDescendant(hasText(tutorial.name))))
            .performScrollTo().performClick()
        awaitTag("ftutter-catalog-item"); rule.onAllNodesWithTag("ftutter-catalog-item")[0].performClick()
        awaitTag("ftutter-post"); rule.onNodeWithTag("ftutter-thread-tool-edit").performClick()
        awaitTag("ftutter-post-comment"); rule.onNodeWithTag("ftutter-post-comment").performTextInput(marker)
        rule.waitUntil(10_000) { runBlocking { app.compatibilityStore.loadPreference("compat.ftutter.drafts") }?.contains(marker) == true }
    }
    private fun awaitPlatform(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 15_000
        while (!condition()) { if (SystemClock.uptimeMillis() > deadline) throw AssertionError(message); SystemClock.sleep(25) }
    }
    /** [underLock]: the share arrives while the lock screen is shown, so it is not read until the unlock. */
    private fun share(underLock: Boolean = false) {
        val content = Uri.parse("content://com.valoser.futacha.test.attachments/audit-m66-draft-${System.nanoTime()}.jpg").also { uri = it }
        val bytes = java.io.ByteArrayOutputStream().also { stream ->
            android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888).apply {
                eraseColor(android.graphics.Color.GREEN); compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, stream); recycle()
            }
        }.toByteArray()
        app.contentResolver.openOutputStream(content, "w")!!.use { it.write(bytes) }
        stopped.set(false)
        val foreignTask = sender.start(content)
        assertNotEquals("The sender must be a distinct task", original.taskId, foreignTask)
        awaitPlatform("Original must reach ON_STOP before the foreign sender dispatches the share") {
            if (!stopped.get()) return@awaitPlatform false
            instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("M66 send once")
                ?.firstOrNull()?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        if (underLock) {
            awaitPlatform("Main must come back with the share") { resumed.get() != null }
            SystemClock.sleep(1_000)
            assertNull("A share under the lock is not read before the unlock", IncomingSharedAttachment.pending.value)
        } else {
            awaitPlatform("Shared bytes must arrive through MainActivity's real content reader") { IncomingSharedAttachment.pending.value != null && resumed.get() != null }
        }
        assertSame(original, resumed.get())
    }
    private fun requestDiscardConfirmation() {
        // Cancelling the first confirmation can restore editor focus and reopen the IME.
        // Back must reach the dialog rather than merely hiding that keyboard.
        // 12-4: real Back keys to the focused window, as a person's. Espresso's closeSoftKeyboard and pressBack pick
        // a root first: right after the confirmation closed, the post dialog's window (TYPE_APPLICATION) had the
        // focus in WM and input but had not yet told the app, so Espresso picked the activity window and waited 10 s
        // for focus that it never gets (5 of 30 alone on emulator-5580; the focus dump showed the dialog focused).
        // The keyboard can also come back just after the check (x86_64, 12-4), so the Back meant for the dialog only
        // hid it: look again before each Back, at most three, and stop as soon as the confirmation is there.
        val device = androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
        val confirmation = { rule.onAllNodesWithText("添付ファイルを破棄して閉じますか？").fetchSemanticsNodes().isNotEmpty() }
        repeat(3) {
            if (confirmation()) return@repeat
            if (imeShown()) {
                device.pressBack()
                awaitPlatform("The first Back only hides the restored keyboard") { !imeShown() }
            }
            rule.waitForIdle()
            if (confirmation()) return@repeat
            device.pressBack()
            val _ = runCatching { rule.waitUntil(3_000) { confirmation() } }
        }
        rule.waitUntil(10_000) { confirmation() }
        rule.onNodeWithText("添付ファイルを破棄して閉じますか？").assertIsDisplayed()
    }
    /** The system's own answer (the dialog's window holds the keyboard, not the activity's). */
    private fun imeShown() = androidx.test.uiautomator.UiDevice.getInstance(instrumentation)
        .executeShellCommand("dumpsys input_method").lineSequence().any { it.trim() == "mInputShown=true" }
    /**
     * 12-4: on return from the share the system restores the dialog's keyboard and then hides it again (~0.5 s), and
     * the button moves with it. A tap sent meanwhile missed it (2 of 20 alone on emulator-5580). Wait until the
     * keyboard state has held for 500 ms and the button for 300 ms, whichever state the keyboard ends in.
     */
    private fun waitForTheLayoutToSettle(text: String) {
        var shown: Boolean? = null
        var shownSince = 0L
        var bounds: androidx.compose.ui.geometry.Rect? = null
        var boundsSince = 0L
        rule.waitUntil(10_000) {
            val now = SystemClock.uptimeMillis()
            val ime = imeShown()
            if (ime != shown) { shown = ime; shownSince = now }
            val b = rule.onNodeWithText(text).fetchSemanticsNode().boundsInWindow
            if (b != bounds) { bounds = b; boundsSince = now }
            now - shownSince >= 500 && now - boundsSince >= 300
        }
    }
    /**
     * Unlocks and waits until the lock screen is gone: the draft's field stays in the tree under the lock overlay, so
     * finding it proved nothing (this helper passed while the app stayed locked). A tap before the attempt counter
     * loaded is ignored by the lock screen, so it is tapped again until the screen goes.
     */
    private fun unlock() {
        rule.waitUntil(10_000) { rule.onAllNodesWithText("解除").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("パスワード").performTextReplacement(password)
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (rule.onAllNodesWithText("解除").fetchSemanticsNodes().isNotEmpty()) {
            check(SystemClock.uptimeMillis() < deadline) { "the lock screen did not go" }
            runCatching { rule.onNodeWithText("解除").performClick() }
            rule.waitForIdle()
            SystemClock.sleep(300)
        }
        assertTrue("the app is shown unlocked", com.valoser.futacha.shared.ui.AppShownUnlocked.value)
        awaitTag("ftutter-post-comment")
    }
    @Test fun sharingPreservesTheOpenDraftAndRequiresExplicitAttachmentAndDiscardConfirmation() {
        openDraft(); share()
        rule.onNodeWithTag("ftutter-post-comment").assertTextContains(marker)
        rule.onNodeWithTag("ftutter-post-detach").assertDoesNotExist()
        rule.onNodeWithText("共有された画像を添付").performScrollTo()
        waitForTheLayoutToSettle("共有された画像を添付")
        rule.onNodeWithText("共有された画像を添付").performClick()
        awaitTag("ftutter-post-detach")
        assertNull(IncomingSharedAttachment.pending.value)
        requestDiscardConfirmation()
        rule.onNodeWithText("キャンセル").performClick()
        rule.onNodeWithTag("ftutter-post-comment").assertTextContains(marker)
        rule.onNodeWithTag("ftutter-post-detach").assertExists()
        requestDiscardConfirmation()
        rule.onNodeWithText("破棄して閉じる").performClick()
        rule.onNodeWithTag("ftutter-post-dialog").assertDoesNotExist()
        Espresso.pressBack(); awaitTag("ftutter-catalog")
        Espresso.pressBack(); awaitTag("ftutter-board-row")
        // Root Back intentionally leaves the target app; Espresso must not
        // require one of its Activities to remain resumed after this operation.
        Espresso.pressBackUnconditionally()
        awaitPlatform("Root Back must return to the external sender task") {
            instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("M66 send once")?.isNotEmpty() == true
        }
        val retainedRoot = !original.isFinishing && !original.isDestroyed
        app.startActivity(requireNotNull(app.packageManager.getLaunchIntentForPackage(app.packageName)))
        awaitPlatform("Launcher must return to Main after the root Back action") { resumed.get() != null }
        if (retainedRoot) assertSame(original, resumed.get())
        awaitTag("ftutter-board-row")
    }
    @Test fun backgroundShareRequiresUnlockAgainAndThenReturnsToTheSameUnsentDraft() {
        openDraft()
        runBlocking { app.appStateStore.setAppLockPassword(password) }
        // Setting a password in an already unlocked foreground session keeps it open.
        // The real ON_STOP in share(), rather than password creation, must require unlock.
        rule.waitForIdle()
        rule.onNodeWithTag("ftutter-post-comment").assertTextContains(marker)
        rule.onNodeWithText("解除").assertDoesNotExist()
        share(underLock = true)
        rule.onNodeWithText("解除").assertIsDisplayed()
        unlock()
        awaitPlatform("After the unlock the share is read through the grant it came with") { IncomingSharedAttachment.pending.value != null }
        rule.onNodeWithTag("ftutter-post-comment").assertTextContains(marker)
        rule.onNodeWithText("共有された画像を添付").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("ftutter-post-detach").assertDoesNotExist()
        assertEquals(0, mains.count { it !== original })
    }
}
