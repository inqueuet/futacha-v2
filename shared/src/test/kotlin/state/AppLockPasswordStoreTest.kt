package com.valoser.futacha.shared.state

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AppLockPasswordStoreTest {
    @Test
    fun aNewPasswordIsStoredAsPbkdf2() = runBlocking {
        val storage = BaseInMemoryPlatformStateStorage()
        val store = AppStateStore(storage)
        store.setAppLockPassword("1234")
        val stored = store.appLockPasswordHash.first()!!
        assertTrue(stored.startsWith("pbkdf2-v1:"), stored)
        assertTrue(verifyAppLockPassword("1234", stored))
        storage.appLockBiometricEnabledState.value = true // an old 「生体認証でも解除する」 (removed 2026-12-08)
        store.clearAppLockPassword()
        assertEquals(false, storage.appLockBiometricEnabledState.value)
        assertNull(store.appLockPasswordHash.first())
        assertEquals("", storage.appLockPasswordHashState.value)
    }

    private val legacy =
        "sha256-v1:0123456789abcdef0123456789abcdef:f2cf210a9bf13ca5830ad8a3b2a6790fff9870ab6454e2885e8a02d2cdb34b3d"

    @Test
    fun unlockingALegacyHashRewritesItAsPbkdf2() = runBlocking {
        val storage = BaseInMemoryPlatformStateStorage()
        storage.appLockPasswordHashState.value = legacy
        val store = AppStateStore(storage)
        val submitter = com.valoser.futacha.shared.ui.AppLockPasswordSubmitter(
            migrateLegacyHash = { password, hash -> store.migrateAppLockPasswordHash(password, hash) }
        )
        val tracker = com.valoser.futacha.shared.ui.AppLockAttemptTracker { 0L }

        assertEquals(com.valoser.futacha.shared.ui.AppLockSubmitOutcome.Failed(false), submitter.submit("9999", legacy, tracker))
        assertEquals(legacy, storage.appLockPasswordHashState.value)

        assertEquals(com.valoser.futacha.shared.ui.AppLockSubmitOutcome.Unlocked, submitter.submit("1234", legacy, tracker))
        val migrated = storage.appLockPasswordHashState.value!!
        assertTrue(migrated.startsWith("pbkdf2-v1:"), migrated)
        assertTrue(verifyAppLockPassword("1234", migrated))
        assertEquals(false, verifyAppLockPassword("9999", migrated))

        // An already migrated hash is left alone.
        assertEquals(com.valoser.futacha.shared.ui.AppLockSubmitOutcome.Unlocked, submitter.submit("1234", migrated, tracker))
        assertEquals(migrated, storage.appLockPasswordHashState.value)
    }

    @Test
    fun aHashChangedMeanwhileIsNotOverwritten() = runBlocking {
        val storage = BaseInMemoryPlatformStateStorage()
        storage.appLockPasswordHashState.value = "pbkdf2-v1:changed-elsewhere"
        val store = AppStateStore(storage)
        assertEquals(false, store.migrateAppLockPasswordHash("1234", legacy))
        assertEquals("pbkdf2-v1:changed-elsewhere", storage.appLockPasswordHashState.value)
        storage.appLockPasswordHashState.value = ""
        assertEquals(false, store.migrateAppLockPasswordHash("1234", legacy))
        assertEquals("", storage.appLockPasswordHashState.value)
    }

    @Test
    fun aFailedRewriteStillUnlocks() = runBlocking {
        val storage = object : BaseInMemoryPlatformStateStorage() {
            override suspend fun replaceAppLockPasswordHashIfUnchanged(expected: String, replacement: String): Boolean =
                throw IllegalStateException("disk full")
        }
        storage.appLockPasswordHashState.value = legacy
        val store = AppStateStore(storage)
        assertEquals(false, store.migrateAppLockPasswordHash("1234", legacy))
        val submitter = com.valoser.futacha.shared.ui.AppLockPasswordSubmitter(
            migrateLegacyHash = { _, _ -> throw IllegalStateException("boom") }
        )
        assertEquals(
            com.valoser.futacha.shared.ui.AppLockSubmitOutcome.Unlocked,
            submitter.submit("1234", legacy, com.valoser.futacha.shared.ui.AppLockAttemptTracker { 0L })
        )
        assertEquals(legacy, storage.appLockPasswordHashState.value)
    }

    @Test
    fun aFailedClearKeepsTheBiometricKey() = runBlocking {
        val storage = object : BaseInMemoryPlatformStateStorage() {
            var failHashWrites = false
            override suspend fun updateAppLockPasswordHash(value: String) {
                if (failHashWrites) throw IllegalStateException("disk full")
                super.updateAppLockPasswordHash(value)
            }
        }
        var keyDeletions = 0
        val store = AppStateStore(storage, deleteAppLockBiometricKey = { keyDeletions++ })
        store.setAppLockPassword("1234")
        storage.failHashWrites = true
        store.clearAppLockPassword()
        assertEquals(0, keyDeletions)
        storage.failHashWrites = false
        store.clearAppLockPassword()
        assertEquals(1, keyDeletions)
    }
}
