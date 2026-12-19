package com.valoser.futacha

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityResultProfileGateRegistryTest {
    @Test
    fun rawActivityResultApisAreConfinedToGenerationGatedLauncher() {
        val root = findProjectRoot()
        val sourceRoots = listOf(
            File(root, "app-android/src/main"),
            File(root, "shared/src/main")
        )
        val sourceFiles = sourceRoots.flatMap { directory ->
            directory.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
        }
        val rawComposeLaunchers = sourceFiles.filter { file ->
            "rememberLauncherForActivityResult(" in file.readText()
        }.map { it.relativeTo(root).invariantSeparatorsPath }.toSet()

        assertEquals(
            "Every Activity Result entry must use the profile/generation-gated wrapper",
            setOf("shared/src/main/kotlin/mode/ExperienceProfileActivityResultLauncher.kt"),
            rawComposeLaunchers
        )

        // Gemini 12-07 r2 R2-H5: MainActivity only watches every result start and return (a held icon change waits for
        // them); those overrides pass each call straight to super and are the only use allowed. They launch nothing.
        val observingOverrides = listOf(
            "override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {",
            "super.startActivityForResult(intent, requestCode, options)",
            "override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {",
            "super.onActivityResult(requestCode, resultCode, data)",
        )
        val main = File(root, "app-android/src/main/java/com/valoser/futacha/MainActivity.kt")
        observingOverrides.forEach { line ->
            assertEquals("MainActivity's observing override: $line", 1, main.readText().split(line).size - 1)
        }
        fun textOf(file: File): String = file.readText().let { text ->
            if (file.canonicalFile == main.canonicalFile) observingOverrides.fold(text) { rest, line -> rest.replace(line, "") } else text
        }
        val forbiddenLegacyCalls = listOf("registerForActivityResult(", "startActivityForResult(", "onActivityResult(")
        forbiddenLegacyCalls.forEach { call ->
            val offenders = sourceFiles.filter { call in textOf(it) }
                .map { it.relativeTo(root).invariantSeparatorsPath }
            assertTrue("Legacy Activity Result API $call found in $offenders", offenders.isEmpty())
        }
    }

    @Test
    fun gatedLauncherCapturesConsumesAndClearsSessionAuthority() {
        val helper = File(
            findProjectRoot(),
            "shared/src/main/kotlin/mode/ExperienceProfileActivityResultLauncher.kt"
        ).readText()

        // The launch goes through launchThroughResultGate, which marks the gate with the current controller and
        // clears it again when the launch throws.
        assertTrue("launchThroughResultGate(resultGate, controllerState.value, purpose)" in helper)
        assertTrue("gate.markLaunched(controller, purpose)" in helper)
        assertTrue("consumeIfCurrent(controllerState.value)" in helper)
        assertTrue("onDispose { resultGate.clear() }" in helper)
        assertTrue("catch (error: Throwable) {\n        gate.clear()\n        throw error" in helper)
    }

    private fun findProjectRoot(): File {
        val workingDirectory = checkNotNull(System.getProperty("user.dir"))
        var current = File(workingDirectory).absoluteFile
        while (true) {
            if (File(current, "settings.gradle.kts").isFile) return current
            current = current.parentFile ?: error("Could not locate project root from $workingDirectory")
        }
    }
}
