package com.valoser.futacha

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FB-INIT: Firebase is started by the app, not by a provider. Owner decision 2026-12-08: there is no collection switch,
 * so the telemetry SDKs start once with the app, in every mode.
 */
class FirebaseStartTest {
    private val app = File("src/main/java/com/valoser/futacha/FutachaApplication.kt").readText()

    @Test fun theTelemetrySdksStartWithTheAppAndNoSwitchRemains() {
        assertEquals("one place configures them", 1, Regex("""AnalyticsTracker\.configure\(""").findAll(app).count())
        val configure = app.indexOf("private suspend fun configureTelemetry()")
        assertTrue(configure >= 0 && app.indexOf("AnalyticsTracker.configure(") > configure)
        assertTrue(app.contains("applicationScope.launch { configureTelemetry() }"))
        assertFalse(app.contains("isTelemetryCollectionEnabled"))
        assertFalse(app.contains("setCollectionEnabled"))
    }

    // Gemini 12-07 Low (FB-INIT): the SDK references set on the IO thread were not volatile.
    @Test fun aStartThatSetsNothingUpIsLoggedAndTheSdkReferencesAreVolatile() {
        val configure = app.substringAfter("private suspend fun configureTelemetry()").substringBefore("\n    }\n")
        // Gemini 12-07 r2 R2-M11: a start that set nothing up counts as failed.
        assertTrue(configure.contains("check(AnalyticsTracker.isConfigured())"))
        for ((file, field) in listOf(
            "PlatformAnalytics.android.kt" to "@Volatile private var analytics:",
            "PlatformPerformance.android.kt" to "@Volatile private var performance:",
            "PlatformCrashReporter.android.kt" to "@Volatile private var crashlytics:",
        )) {
            assertTrue(file, File("../shared/src/main/kotlin/analytics/$file").readText().contains(field))
        }
    }

    // Owner decision 2026-12-08: Crashlytics and Performance collect always; Analytics keeps Firebase's automatic events.
    @Test fun collectionIsTurnedOnWhenTheSdksStart() {
        for ((file, call) in listOf(
            "AnalyticsTracker.kt" to "PlatformAnalytics.setAnalyticsCollectionEnabled(true)",
            "CrashReporter.kt" to "PlatformCrashReporter.setCrashlyticsCollectionEnabled(true)",
            "PerformanceTracker.kt" to "PlatformPerformance.setPerformanceCollectionEnabled(true)",
        )) {
            val source = File("../shared/src/main/kotlin/analytics/$file").readText()
            assertTrue(file, source.contains(call))
            assertFalse(file, source.contains("collectionEnabled.value"))
        }
    }

    @Test fun noProviderStartsFirebaseBeforeTheApp() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val provider = manifest.indexOf("com.google.firebase.provider.FirebaseInitProvider")
        assertTrue(provider >= 0 && manifest.indexOf("tools:node=\"remove\"", provider) in provider until provider + 300)
    }
}
