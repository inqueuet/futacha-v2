@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.shared.state.createAppStateStore
import com.valoser.futacha.shared.state.createPlatformStateStorage
import com.valoser.futacha.shared.ui.FutachaApp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Launcher shortcuts (Phase 10, 10-14). */
class AppShortcutsInstrumentedTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun staticShortcutsGoThroughTheExternalEntry() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val shortcuts = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_MANIFEST)
            .associateBy { it.id }
        assertEquals(setOf("new", "saved"), shortcuts.keys)
        mapOf("new" to "futacha://shortcut/new", "saved" to "futacha://shortcut/saved").forEach { (id, link) ->
            val intent = shortcuts.getValue(id).intent
            assertEquals(Intent.ACTION_VIEW, intent.action)
            assertEquals(link, intent.dataString)
            assertEquals(ExternalIntentActivity::class.java.name, intent.component?.className)
        }
        assertEquals("新着", shortcuts.getValue("new").shortLabel)
        assertEquals("保存済み", shortcuts.getValue("saved").shortLabel)
    }

    @Test
    fun lockedAppOpensTheShortcutOnlyAfterTheUnlock() {
        val folder = File(rule.activity.cacheDir, "shortcut-lock-${System.nanoTime()}").apply { mkdirs() }
        val context = object : ContextWrapper(rule.activity.applicationContext) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = folder
        }
        val store = createAppStateStore(context)
        val storage = createPlatformStateStorage(context)
        val previousPasswordHash = runBlocking { store.appLockPasswordHash.first() }
        val shortcut = mutableStateOf<String?>(null)
        var consumed = false
        try {
            runBlocking { store.clearAppLockPassword() }
            rule.setContent {
                FutachaApp(
                    stateStore = store,
                    fileSystem = com.valoser.futacha.shared.util.createFileSystem(context),
                    platformShortcut = shortcut.value,
                    onPlatformShortcutConsumed = { consumed = true; shortcut.value = null }
                )
            }
            rule.waitUntil(10_000) { rule.onAllNodesWithContentDescription("メニュー").fetchSemanticsNodes().isNotEmpty() }
            runBlocking { store.setAppLockPassword("shortcut-password") }
            rule.waitForIdle()
            rule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            rule.onNodeWithText("解除").assertIsDisplayed()
            rule.runOnUiThread { shortcut.value = "futacha://shortcut/saved" }
            rule.waitForIdle()
            rule.onNodeWithText("解除").assertIsDisplayed()
            rule.onNodeWithText("保存済みスレッド").assertDoesNotExist()
            assertFalse(consumed)
            rule.onNodeWithText("パスワード").performTextInput("shortcut-password")
            rule.onNodeWithText("解除").performClick()
            rule.waitUntil(10_000) { consumed }
            rule.waitUntil(10_000) {
                rule.onAllNodesWithContentDescription("戻る").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("保存済みスレッド").assertIsDisplayed()
        } finally {
            rule.runOnUiThread { shortcut.value = null }
            runBlocking { storage.updateAppLockPasswordHash(previousPasswordHash.orEmpty()) }
            store.close()
        }
    }
}
