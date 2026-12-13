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
}
