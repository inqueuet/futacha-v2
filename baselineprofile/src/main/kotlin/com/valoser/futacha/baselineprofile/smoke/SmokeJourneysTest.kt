package com.valoser.futacha.baselineprofile.smoke

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.valoser.futacha.baselineprofile.FutachaProfile
import com.valoser.futacha.baselineprofile.runCommonThreadRoundTrip
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Phase 12, 12-1. Journey numbers follow the design (docs/archive/v2-phase12-design.md, 3). */
@RunWith(AndroidJUnit4::class)
class SmokeJourneysTest {
    // 1: start and see the board list, in every mode.
    @Test fun j01StartFutacha() = smokeJourney(FutachaProfile.FUTACHA) {}
    @Test fun j01StartToshiakiCompat() = smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) {}
    @Test fun j01StartFutaber() = smokeJourney(FutachaProfile.FUTABER) {}
    @Test fun j01StartFtutter() = smokeJourney(FutachaProfile.FTUTTER) {}

    // 2: board, catalog, thread, back, back (the tutorial board), in every mode.
    @Test fun j02ThreadRoundTripFutacha() = roundTrip(FutachaProfile.FUTACHA)
    @Test fun j02ThreadRoundTripToshiakiCompat() = roundTrip(FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun j02ThreadRoundTripFutaber() = roundTrip(FutachaProfile.FUTABER)
    @Test fun j02ThreadRoundTripFtutter() = roundTrip(FutachaProfile.FTUTTER)

    private fun roundTrip(profile: FutachaProfile) = smokeJourney(profile) { runCommonThreadRoundTrip(it, profile) }

    // 3: save a thread and find it in the saved list.
    @Test fun j03SaveThreadFutacha() = smokeJourney(FutachaProfile.FUTACHA) { saveThreadFutacha(it) }
    @Test fun j03SaveThreadToshiakiCompat() = smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) { saveThreadToshiakiCompat(it) }

    // 4: open settings and its main sections (display, save, privacy, AI), and come back.
    @Test fun j04SettingsFutacha() = smokeJourney(FutachaProfile.FUTACHA) { visitMainSettings(it, FutachaProfile.FUTACHA) }
    @Test fun j04SettingsToshiakiCompat() = smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) {
        visitMainSettings(it, FutachaProfile.TOSHIAKI_COMPAT)
    }
    @Test fun j04SettingsFutaber() = smokeJourney(FutachaProfile.FUTABER) { visitMainSettings(it, FutachaProfile.FUTABER) }
    @Test fun j04SettingsFtutter() = smokeJourney(FutachaProfile.FTUTTER) { visitMainSettings(it, FutachaProfile.FTUTTER) }

    // 5: share in: text (a notice only) and an image, attached in the next reply form. Nothing is sent.
    @Test fun j05ShareInFutacha() = smokeJourney(FutachaProfile.FUTACHA) { shareIn(it, FutachaProfile.FUTACHA) }
    @Test fun j05ShareInToshiakiCompat() = smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) { shareIn(it, FutachaProfile.TOSHIAKI_COMPAT) }
    @Test fun j05ShareInFutaber() = smokeJourney(FutachaProfile.FUTABER) { shareIn(it, FutachaProfile.FUTABER) }
    @Test fun j05ShareInFtutter() = smokeJourney(FutachaProfile.FTUTTER) { shareIn(it, FutachaProfile.FTUTTER) }

    // 6: an external futacha:// link (no real site URL is opened).
    @Test fun j06LinkFutacha() = smokeJourney(FutachaProfile.FUTACHA) { openSettingsByLink(it, FutachaProfile.FUTACHA) }
    @Test fun j06LinkToshiakiCompat() = smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) {
        openSettingsByLink(it, FutachaProfile.TOSHIAKI_COMPAT)
    }
    @Test fun j06LinkFutaber() = smokeJourney(FutachaProfile.FUTABER) { openSettingsByLink(it, FutachaProfile.FUTABER) }
    @Test fun j06LinkFtutter() = smokeJourney(FutachaProfile.FTUTTER) { openSettingsByLink(it, FutachaProfile.FTUTTER) }

    // 7: the static shortcuts. In ふたちゃ they open their screens; elsewhere they open the mode's first screen.
    @Test fun j07ShortcutSavedFutacha() = smokeJourney(FutachaProfile.FUTACHA) { openSavedShortcut(it) }
    @Test fun j07ShortcutNewFutacha() = smokeJourney(FutachaProfile.FUTACHA) { openNewShortcut(it, FutachaProfile.FUTACHA) }
    @Test fun j07ShortcutNewToshiakiCompat() = smokeJourney(FutachaProfile.TOSHIAKI_COMPAT) {
        openNewShortcut(it, FutachaProfile.TOSHIAKI_COMPAT)
    }

    // 8: a watch-word notification, opened from the shade.
    @Test fun j08WatchAlertFutacha() = smokeJourney(FutachaProfile.FUTACHA) { openWatchAlert(it) }

    // 9: read aloud and stop it from the notification (volume 0; without a speech engine only the start is seen).
    @Test fun j09ReadAloudFutacha() = smokeJourney(FutachaProfile.FUTACHA) { readAloud(it, FutachaProfile.FUTACHA) }
    @Test fun j09ReadAloudFutaber() = smokeJourney(FutachaProfile.FUTABER) { readAloud(it, FutachaProfile.FUTABER) }

    // 10: the support section opens and says billing is not available (no Play on the AOSP image).
    @Test fun j10SupportFutacha() = smokeJourney(FutachaProfile.FUTACHA) { openSupportSection(it) }

    // 11: image edit: pick an image, open the models and see the AI section (installing it is 12-2).
    @Test fun j11ImageEditAiSectionFutacha() = smokeJourney(FutachaProfile.FUTACHA) { imageEditAiSection(it) }

    // 12: app lock: set a password, go to the background, come back to the lock screen, unlock.
    @Test fun j12AppLockFutacha() = smokeJourney(FutachaProfile.FUTACHA) { lockAndUnlock(it) }

    // 13: switch modes around the cycle and see the new mode's board list. The app must come back by itself.
    @Test fun j13SwitchFutachaToToshiakiCompat() = modeSwitch(FutachaProfile.FUTACHA, FutachaProfile.TOSHIAKI_COMPAT)
    @Test fun j13SwitchToshiakiCompatToFutaber() = modeSwitch(FutachaProfile.TOSHIAKI_COMPAT, FutachaProfile.FUTABER)
    @Test fun j13SwitchFutaberToFtutter() = modeSwitch(FutachaProfile.FUTABER, FutachaProfile.FTUTTER)
    @Test fun j13SwitchFtutterToFutacha() = modeSwitch(FutachaProfile.FTUTTER, FutachaProfile.FUTACHA)

    private fun modeSwitch(from: FutachaProfile, to: FutachaProfile) = smokeJourney(from) { device ->
        val cameBack = switchMode(device, from, to)
        assertTrue(
            "${from.name} -> ${to.name}: the new mode works, but the app did not reopen by itself after the switch " +
                "(it had to be started from the launcher)",
            cameBack
        )
    }
}
