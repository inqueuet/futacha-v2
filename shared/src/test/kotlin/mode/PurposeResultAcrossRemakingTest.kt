package com.valoser.futacha.shared.mode

import android.app.Activity
import android.content.Intent
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.core.app.ActivityOptionsCompat
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What a picker was opened for comes back with its result, also when the screen is made again while the other app
 * shows: the toshiaki backup pickers kept it in screen state, and a remade screen restored settings from the folder
 * chosen for a save. A second opening while one is waited for is refused and keeps the first one's purpose (it used to
 * change the screen's purpose and keep the first wait).
 */
@RunWith(RobolectricTestRunner::class)
class PurposeResultAcrossRemakingTest {
    @get:Rule val compose = createComposeRule()

    private class Registry : ActivityResultRegistry() {
        val launched = mutableListOf<Int>()
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?) {
            launched += requestCode
        }
    }

    private val registry = Registry()
    private val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry: ActivityResultRegistry = registry
    }
    private val controller = ExperienceProfileUiController(
        isAvailable = true, activeProfile = ExperienceProfile.TOSHIAKI_COMPAT, sessionGeneration = 4L,
        isSessionActive = true, isSessionAuthoritativelyCurrent = { true },
    )

    private fun setUp(results: MutableList<String?>, launches: MutableList<ExperienceProfileActivityResultLauncher<Intent>>): StateRestorationTester {
        val tester = StateRestorationTester(compose)
        tester.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner, LocalExperienceProfileUiController provides controller) {
                val launcher = rememberPurposeResultLauncher(ActivityResultContracts.StartActivityForResult()) { _, _, purpose ->
                    results += purpose
                }
                launches += launcher
            }
        }}
        return tester
    }

    @Test fun thePurposeComesBackWithTheResultAfterTheScreenIsMadeAgain() {
        val results = mutableListOf<String?>()
        val launches = mutableListOf<ExperienceProfileActivityResultLauncher<Intent>>()
        val tester = setUp(results, launches)
        compose.runOnIdle { assertEquals(ResultLaunch.STARTED, launches.last().launch(Intent("pick"), "save_settings")) }
        tester.emulateSavedInstanceStateRestore()
        compose.runOnIdle { registry.dispatchResult(registry.launched.single(), Activity.RESULT_OK, Intent()) }
        compose.waitForIdle()
        assertEquals(listOf<String?>("save_settings"), results)
    }

    @Test fun aSecondOpeningWhileOneIsWaitedForKeepsTheFirstPurpose() {
        val results = mutableListOf<String?>()
        val launches = mutableListOf<ExperienceProfileActivityResultLauncher<Intent>>()
        setUp(results, launches)
        compose.runOnIdle {
            assertEquals(ResultLaunch.STARTED, launches.last().launch(Intent("pick"), "save_ng"))
            assertEquals(ResultLaunch.ALREADY_WAITING, launches.last().launch(Intent("pick"), "legacy"))
            registry.dispatchResult(registry.launched.single(), Activity.RESULT_OK, Intent())
        }
        compose.waitForIdle()
        assertEquals(listOf<String?>("save_ng"), results)
    }
}

/** The toshiaki backup purposes: only the names given at the opening are read back; anything else does nothing. */
class ToshiakiBackupPurposeTest {
    @Test fun onlyTheNamesGivenAtTheOpeningAreReadBack() {
        for (purpose in com.valoser.futacha.shared.ui.toshiaki.ToshiakiFolderBackupPurpose.entries) {
            assertEquals(purpose, com.valoser.futacha.shared.ui.toshiaki.ToshiakiFolderBackupPurpose.of(purpose.wire))
        }
        for (purpose in com.valoser.futacha.shared.ui.toshiaki.ToshiakiFileBackupPurpose.entries) {
            assertEquals(purpose, com.valoser.futacha.shared.ui.toshiaki.ToshiakiFileBackupPurpose.of(purpose.wire))
        }
        for (other in listOf(null, "", "settings", "ng", "SAVE_SETTINGS", "legacy ")) {
            assertEquals(null, com.valoser.futacha.shared.ui.toshiaki.ToshiakiFolderBackupPurpose.of(other), "$other")
        }
        for (other in listOf(null, "", "save_settings", "legacy", "NG")) {
            assertEquals(null, com.valoser.futacha.shared.ui.toshiaki.ToshiakiFileBackupPurpose.of(other), "$other")
        }
    }
}
