package com.valoser.futacha.architecture

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Robolectric (a JVM stand-in for Android) reaches only the JVM tests: a module adds it with `testImplementation`, and
 * shared test fixtures compile against it only (`testFixturesCompileOnly`), since the device tests take those fixtures
 * too. The wearable core's fixtures had it as `testFixturesImplementation`, which put Robolectric and its 34 libraries on
 * the phone's device-test classpath through `androidTestImplementation(testFixtures(...))`.
 */
class DeviceTestClasspathArchitectureTest {
    private val allowed = setOf("testImplementation", "testFixturesCompileOnly")

    @Test fun robolectricReachesOnlyTheJvmTests() {
        val root = File("..").canonicalFile
        val buildFiles = root.listFiles().orEmpty().map { File(it, "build.gradle.kts") }.filter { it.isFile } + File(root, "build.gradle.kts")
        assertTrue("the build files are read", buildFiles.any { it.parentFile.name == "core-wearable" })
        val uses = buildFiles.flatMap { file ->
            file.readLines().mapNotNull { line -> USE.find(line)?.let { "${file.parentFile.name}: ${it.groupValues[1]}" } }
        }
        assertTrue("Robolectric's uses are seen", uses.isNotEmpty())
        assertEquals("Robolectric on a classpath other than the JVM tests'", emptyList<String>(),
            uses.filter { it.substringAfter(": ") !in allowed })
    }

    @Test fun theCheckReadsAConfigurationName() {
        assertEquals("testFixturesImplementation", USE.find("    testFixturesImplementation(libs.robolectric)")?.groupValues?.get(1))
        assertEquals(null, USE.find("    // testImplementation(libs.robolectric) in a comment"))
    }

    private companion object {
        val USE = Regex("""^\s*(\w+)\(\s*libs\.robolectric\b""")
    }
}
