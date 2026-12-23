package com.valoser.futacha.shared.ui

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * futacha's start-up lock: a password the store did not save reaches the lock settings as "not saved", so they say so
 * instead of leaving the person to think the new password (or no lock) is in place.
 */
class AppLockPasswordNotSavedTest {
    private fun callbacks(scope: kotlinx.coroutines.CoroutineScope, saved: Boolean, asked: MutableList<String>) =
        buildFutachaPreferenceMutationCallbacks(
            coroutineScope = com.valoser.futacha.shared.ui.LastingWork.onTheTestsScope(scope),
            inputs = FutachaPreferenceMutationInputs(
                setBackgroundRefreshEnabled = { true },
                setLightweightModeEnabled = { true },
                setAppLockPassword = { password -> asked += "set:$password"; saved },
                clearAppLockPassword = { asked += "clear"; saved },
                setManualSaveDirectory = { true },
                setAttachmentPickerPreference = { true },
                setSaveDirectorySelection = { true },
                setManualSaveLocation = { true },
                setPreferredFileManager = { _, _ -> true },
                setThreadMenuEntries = { true },
                setCatalogNavEntries = { true }
            ),
            onNotSaved = { error("every write is taken here") }
        )

    @Test
    fun aPasswordThatWasNotSavedIsToldAsNotSaved() = runTest {
        val asked = mutableListOf<String>()
        val notSaved = callbacks(this, saved = false, asked)
        assertFalse(notSaved.onAppLockPasswordChanged("abcd"))
        assertFalse(notSaved.onAppLockCleared())
        val saved = callbacks(this, saved = true, asked)
        assertTrue(saved.onAppLockPasswordChanged("abcd"))
        assertTrue(saved.onAppLockCleared())
        assertEquals(listOf("set:abcd", "clear", "set:abcd", "clear"), asked)
    }
}
