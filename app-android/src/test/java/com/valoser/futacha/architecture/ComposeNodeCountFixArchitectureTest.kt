package com.valoser.futacha.architecture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every module that compiles Compose takes the fix of its wrong node count (`ComposeNodeCountFixFactory`): an app without
 * it ships the crash, and a library without it tests on another runtime than the phone's.
 */
class ComposeNodeCountFixArchitectureTest {
    private val root = listOf(File("."), File("..")).first { File(it, "settings.gradle.kts").isFile }

    @Test fun everyModuleWithComposeHasTheFix() {
        val withCompose = root.listFiles().orEmpty().map { it.resolve("build.gradle.kts") }
            .filter { it.isFile && "alias(libs.plugins.kotlin.compose)" in it.readText() }
        assertTrue("found only ${withCompose.map { it.parentFile.name }}", withCompose.size >= 3)
        assertEquals(emptyList<String>(), withCompose.filterNot { FIX in it.readText() }.map { it.parentFile.name })
    }

    private companion object {
        val FIX = Regex("""(?m)^\s*id\("futacha\.compose\.node\.count\.fix"\)""")
    }
}
