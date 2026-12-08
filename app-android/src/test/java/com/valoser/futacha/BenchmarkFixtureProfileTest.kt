package com.valoser.futacha

import com.valoser.futacha.shared.compat.ExperienceProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BenchmarkFixtureProfileTest {
    @Test
    fun missingProfileSelectsFutacha() {
        assertEquals(ExperienceProfile.FUTACHA, parseBenchmarkFixtureProfile(null))
    }

    @Test
    fun everyKnownProfileNameIsAccepted() {
        ExperienceProfile.entries.forEach { profile ->
            assertEquals(profile, parseBenchmarkFixtureProfile(profile.name))
        }
    }

    @Test
    fun unknownProfileIsRejectedWithoutThrowing() {
        assertNull(parseBenchmarkFixtureProfile("NOT_A_PROFILE"))
        assertNull(parseBenchmarkFixtureProfile(""))
        assertNull(parseBenchmarkFixtureProfile("futacha"))
    }

    // Audit 70: every shipping startup looked for the benchmark file.
    @org.junit.Test
    fun aShippingBuildDoesNotLookForTheBenchmarkFile() {
        var asked = false
        org.junit.Assert.assertNull(benchmarkLargeThreadFile(enabled = false) { asked = true; "/data" })
        org.junit.Assert.assertFalse(asked)
        org.junit.Assert.assertEquals(
            java.io.File("/data", "no_backup"),
            benchmarkLargeThreadFile(enabled = true) { "/data" }?.parentFile
        )
        org.junit.Assert.assertFalse(BuildConfig.BENCHMARK_FIXTURE_ENABLED)
    }
}
