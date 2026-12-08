package com.valoser.futacha

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** B-7: only a build signed for shipping sends its R8 mapping; benchmark and measure-key builds never do. */
class CrashlyticsMappingUploadTest {
    private val build = File("build.gradle.kts").readText()

    @Test fun onlyTheReleaseBuildTypeCanUpload() {
        assertTrue(build.contains("val upload = name == \"release\" && uploadsCrashlyticsMapping"))
        assertTrue(build.contains("?.mappingFileUploadEnabled = upload"))
    }

    @Test fun theMeasuringKeystoreAndUnsignedBuildsDoNotUpload() {
        assertTrue(build.contains("injectedSigningStore != null && File(injectedSigningStore).name == \"measure.jks\" -> false"))
        // Gemini 12-07 r2 Low: an injected keystore counts only when AGP signs with it; otherwise the release signing.
        val decision = build.substringAfter("val uploadsCrashlyticsMapping").substringBefore("\nandroid.buildTypes")
        assertTrue(decision.indexOf("-> false") < decision.indexOf("hasInjectedSigningConfig -> true"))
        assertTrue(decision.contains("else -> hasReleaseSigningConfig"))
        assertTrue(build.contains("signingProperty(\"FUTACHA_RELEASE_STORE_FILE\")?.takeIf { it.isNotBlank() }"))
        // Gemini 12-07 Low: an empty store path is no keystore.
        assertTrue(build.contains("providers.gradleProperty(\"android.injected.signing.store.file\").orNull?.takeIf { it.isNotBlank() }"))
        assertTrue(build.contains("providers.gradleProperty(\"futacha.uploadCrashlyticsMapping\")"))
    }
}
