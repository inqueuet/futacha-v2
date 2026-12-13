package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Owner decisions 2026-12-08 and 2026-12-13 (「自動のイベントのみ取得せよ」): Firebase Analytics collects only its
 * automatic events, Crashlytics and Performance only what they collect themselves. No code of the app's sends an event,
 * a user property or an id of its own, or measures a trace of its own.
 */
class TelemetryArchitectureTest {
    private val ownTelemetry = Regex(
        """\.\s*(logEvent|setUserProperty|setUserId|setDefaultEventParameters|setConsent|newTrace|startTrace|newHttpMetric)\s*\(""" +
            """|@AddTrace\b"""
    )

    @Test fun theAppSendsNoEventsOrTracesOfItsOwn() {
        val files = Konsist.scopeFromProduction().files.toList()
        assertTrue("the production code is read (${files.size} files)", files.size > 500)
        assertTrue("the Analytics start is among them", files.any { it.name == "PlatformAnalytics" })
        val found = files.flatMap { file ->
            ownTelemetry.findAll(blankCommentsAndStrings(file.text)).map { "${file.name}: ${it.value}" }.toList()
        }
        assertEquals("events, user properties or traces of the app's own", emptyList<String>(), found)
    }

    /**
     * Firebase is started in one place only (`ensureFirebaseInitialized`), which takes Play services' background
     * detector first, as the main thread does when an activity is created. A start elsewhere took the locks the other
     * way round: the one-argument `FirebaseApp.initializeApp(context)` held Firebase's global lock while a part waited
     * for the detector (the app froze), and without it Remote Config's instances were added while the main thread walked
     * them (the app crashed). The start uses the form with options and a name, so a test can give it options
     * (`FirebaseStartLockOrderTest`).
     */
    @Test fun firebaseIsStartedInOnePlaceAndNeverWithTheOneArgumentForm() {
        val files = Konsist.scopeFromProduction().files.toList()
        val starts = files.flatMap { file ->
            Regex("""\binitializeApp\s*\(([^()]*(\([^()]*\))?[^()]*)\)""").findAll(blankCommentsAndStrings(file.text))
                .map { file.name to it.groupValues[1].split(',').size }.toList()
        }
        assertEquals("Firebase starts, by file and argument count", listOf("FirebaseInitialization" to 3), starts)
    }
}
