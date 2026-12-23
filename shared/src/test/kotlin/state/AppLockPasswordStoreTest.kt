package com.valoser.futacha.shared.state

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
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

    /** The hash of a new password takes a while: a 解除 pressed during it is the newer, and the lock stays off. */
    @Test
    fun aClearAskedForWhileAPasswordIsBeingHashedStands() = runBlocking {
        val storage = BaseInMemoryPlatformStateStorage()
        val store = AppStateStore(storage)
        assertTrue(store.setAppLockPassword("1234"))
        val change = async(start = CoroutineStart.UNDISPATCHED) { store.setAppLockPassword("5678") }
        val clear = async(start = CoroutineStart.UNDISPATCHED) { store.clearAppLockPassword() }
        assertTrue(change.await() && clear.await())
        assertEquals("", storage.appLockPasswordHashState.value)
        // And of two passwords the later one is kept, whichever is hashed first.
        val first = async(start = CoroutineStart.UNDISPATCHED) { store.setAppLockPassword("1111") }
        val second = async(start = CoroutineStart.UNDISPATCHED) { store.setAppLockPassword("2222") }
        assertTrue(first.await() && second.await())
        assertTrue(verifyAppLockPassword("2222", storage.appLockPasswordHashState.value!!))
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

    /** What the lock screen, the notifications and the watch read: a damaged value locks, and a new password ends it. */
    @Test
    fun aDamagedStoredValueIsStillALockForEveryReader() = runBlocking {
        val storage = BaseInMemoryPlatformStateStorage()
        val store = AppStateStore(storage)
        for (damaged in listOf(legacy.dropLast(1), "pbkdf2-v1:1:2:3", "later-v9:abc")) {
            storage.appLockPasswordHashState.value = damaged
            assertTrue(isAppLockDeviceCredentialMarker(store.appLockPasswordHash.first()), damaged)
        }
        assertTrue(store.setAppLockPassword("1234"))
        assertTrue(verifyAppLockPassword("1234", store.appLockPasswordHash.first()))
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
