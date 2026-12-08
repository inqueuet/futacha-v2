package com.valoser.futacha

import androidx.test.core.app.ApplicationProvider
import com.valoser.futacha.compat.AndroidExperienceProfileStore
import com.valoser.futacha.compat.AndroidLauncherAliasReconciler
import com.valoser.futacha.compat.AndroidModeSwitchCoordinator
import com.valoser.futacha.shared.compat.ExperienceProfile
import com.valoser.futacha.shared.model.AppIconVariant
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.After
import org.junit.runner.RunWith
import androidx.test.ext.junit.runners.AndroidJUnit4

// Gemini 12-07 r2 R2-M08: a switch that leaves the launcher aliases (H-09) changed them in its rollback and in the
// recovery of an earlier interrupted switch, closing the visible task it meant to keep.
@RunWith(AndroidJUnit4::class)
class ModeSwitchRollbackAliasInstrumentedTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @After fun clean() {
        (1..3).forEach { context.deleteSharedPreferences("rollback-alias-test-$it") }
    }

    @Test fun aFailedSwitchThatLeftTheAliasesRollsBackWithoutTouchingThem() = runBlocking {
        val store = AndroidExperienceProfileStore(context, "rollback-alias-test-1")
        val reconciled = mutableListOf<ExperienceProfile>()
        val coordinator = AndroidModeSwitchCoordinator(
            store, AndroidLauncherAliasReconciler { profile, _ -> reconciled += profile },
            afterProfilePersisted = { error("injected") },
        )
        val result = coordinator.switchTo(ExperienceProfile.TOSHIAKI_COMPAT, AppIconVariant.Current, reconcileAliases = false)
        assertTrue(result.isFailure)
        assertEquals(ExperienceProfile.FUTACHA, store.readActiveProfile())
        assertEquals("rolled back without the aliases", emptyList<ExperienceProfile>(), reconciled)
    }

    @Test fun theSameFailureWithTheAliasesPutsThemBack() = runBlocking {
        val store = AndroidExperienceProfileStore(context, "rollback-alias-test-2")
        val reconciled = mutableListOf<ExperienceProfile>()
        val coordinator = AndroidModeSwitchCoordinator(
            store, AndroidLauncherAliasReconciler { profile, _ -> reconciled += profile },
            afterProfilePersisted = { error("injected") },
        )
        assertTrue(coordinator.switchTo(ExperienceProfile.TOSHIAKI_COMPAT, AppIconVariant.Current).isFailure)
        assertEquals(listOf(ExperienceProfile.TOSHIAKI_COMPAT, ExperienceProfile.FUTACHA), reconciled)
    }

    @Test fun anInterruptedSwitchRecoveredByOneThatLeavesTheAliasesLeavesThemToo() = runBlocking {
        val store = AndroidExperienceProfileStore(context, "rollback-alias-test-3")
        // An earlier switch to としあき(仮) cut short after its journal was written.
        store.beginSwitch(ExperienceProfile.FUTACHA, ExperienceProfile.TOSHIAKI_COMPAT)
        val reconciled = mutableListOf<ExperienceProfile>()
        val coordinator = AndroidModeSwitchCoordinator(store, AndroidLauncherAliasReconciler { profile, _ -> reconciled += profile })
        coordinator.switchTo(ExperienceProfile.TOSHIAKI_COMPAT, AppIconVariant.Current, reconcileAliases = false)
        assertEquals(ExperienceProfile.TOSHIAKI_COMPAT, store.readActiveProfile())
        assertEquals(emptyList<ExperienceProfile>(), reconciled)
    }
}
