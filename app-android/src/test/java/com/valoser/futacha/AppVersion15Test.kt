package com.valoser.futacha

import com.valoser.futacha.shared.version.isNewerVersion
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Audit 2026-12-08 S16-05: a release still named 14.9 was never offered to 14.9 users by the GitHub update check,
 * or offered for ever after a v15.0 tag. The phone and the watch are 15.0, with versionCode raised by one, and the
 * check offers a v15.0 tag to 14.9 but not to 15.0.
 */
class AppVersion15Test {
    private fun defaults(path: String): Pair<Long, String> {
        val text = File(path).readText()
        val code = Regex("""(?m)^\s*versionCode = ([0-9_]+)""").find(text)!!.groupValues[1].replace("_", "").toLong()
        val name = Regex("""(?m)^\s*versionName = "([^"]+)"""").find(text)!!.groupValues[1]
        return code to name
    }

    @Test
    fun thePhoneAndTheWatchAre15() {
        // 273 → 274 → 275: the owner had the phone bundle rebuilt twice on 2026-12-09; 276 on 2026-12-13, 277 on
        // 2026-12-18 and 278 on 2026-12-19 (both bundles one up each time); 279 is 15.1 (2026-12-23),
        // 280 is 15.2 (2026-12-24), 281 is 15.3 (2026-12-25), 282 is 15.4 (2026-12-26) and
        // 283 is 15.5 and 284 is 15.6 (both 2026-12-28), and 285 is 15.7 (2026-12-30).
        assertEquals(285L to "15.7", defaults("build.gradle.kts"))
        // 100_000_040 → 100_000_041: Phase 14 changed the watch's code (11-S2; design 11-2, item 6).
        // 100_000_041 → 100_000_042: the owner had both bundles rebuilt one up on 2026-12-13; 100_000_043 on 2026-12-18,
        // 100_000_044 on 2026-12-19; 100_000_045 is 15.1, 100_000_046 is 15.2,
        // 100_000_047 is 15.3, 100_000_048 is 15.4, 100_000_049 is 15.5, 100_000_050 is 15.6 and 100_000_051 is 15.7.
        assertEquals(100_000_051L to "15.7", defaults("../app-wear/build.gradle.kts"))
    }

    @Test
    fun theUpdateCheckOffersAV15TagOnlyToOlderVersions() {
        assertTrue(isNewerVersion("14.9", "v15.0".removePrefix("v")))
        assertTrue(isNewerVersion("14.7", "15.0"))
        assertFalse(isNewerVersion("15.0", "15.0"))
        assertFalse(isNewerVersion("15.0", "14.9"))
        assertTrue(isNewerVersion("15.0", "15.1"))
    }
}
