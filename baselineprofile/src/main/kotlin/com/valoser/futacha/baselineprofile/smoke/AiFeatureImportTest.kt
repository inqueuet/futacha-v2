package com.valoser.futacha.baselineprofile.smoke

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.valoser.futacha.baselineprofile.FutachaProfile
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Phase 12, 12-2: the AI feature (:feature_ai) imported from the app's model screen. Only for a bundletool
 * `--local-testing` install, which tools/dev/ai-split.sh makes before it calls this class with
 * `-e futacha.aiSplit true`: the plain benchmarkRelease APK of the smoke runs has no split to import, so the class
 * is skipped there. The app's data is kept (the local-testing split APKs live in the app's files).
 */
@RunWith(AndroidJUnit4::class)
class AiFeatureImportTest {
    @Test fun importTheAiFeature() {
        assumeTrue(
            "Only after a --local-testing install (tools/dev/ai-split.sh)",
            InstrumentationRegistry.getArguments().getString("futacha.aiSplit") == "true"
        )
        smokeJourney(FutachaProfile.FUTACHA, clearData = false) { importAiFeature(it) }
    }
}
