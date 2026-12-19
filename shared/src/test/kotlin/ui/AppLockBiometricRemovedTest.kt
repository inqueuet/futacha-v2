package com.valoser.futacha.shared.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import com.valoser.futacha.shared.state.buildAppLockPasswordHash
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Owner 2026-12-08: 「生体認証でも解除する」 is removed (the lock screen never offered it). Settings saved by an older
 * version with it turned on still load, the lock still asks for the password and opens with it, and turning the lock
 * off clears the old flag.
 */
@RunWith(RobolectricTestRunner::class)
class AppLockBiometricRemovedTest {
    @get:Rule val compose = createComposeRule()

    @Test fun anOldBiometricFlagStillAsksForThePassword() {
        val storage = BaseInMemoryPlatformStateStorage()
        val hash = buildAppLockPasswordHash("1234", salt = "00112233445566778899aabbccddeeff")
        storage.appLockPasswordHashState.value = hash
        storage.appLockBiometricEnabledState.value = true
        val store = AppStateStore(storage, deleteAppLockBiometricKey = {})
        assertEquals(hash, runBlocking { store.appLockPasswordHash.first() })

        var unlocked = 0
        compose.setContent {
            CompositionLocalProvider(LocalAppLockStateStore provides store) {
                FutachaAppLockScreen(passwordHash = hash, onUnlocked = { unlocked++ })
            }
        }
        compose.onNodeWithText("生体認証で解除").assertDoesNotExist()
        compose.onNodeWithText("パスワード").performTextInput("1234")
        compose.onNodeWithText("解除").performClick()
        compose.waitUntil(10_000) { unlocked == 1 }

        runBlocking { store.clearAppLockPassword() }
        assertNull(runBlocking { store.appLockPasswordHash.first() })
        assertTrue(!storage.appLockBiometricEnabledState.value, "turning the lock off clears the old flag")
    }
}
