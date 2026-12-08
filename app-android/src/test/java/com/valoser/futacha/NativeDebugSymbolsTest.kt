package com.valoser.futacha

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 2-2 #11: the release AAB carries the native libraries' symbol tables, named explicitly rather than left to AGP. */
class NativeDebugSymbolsTest {
    @Test fun theReleaseBuildTypeNamesTheSymbolTableLevel() {
        val build = File("build.gradle.kts").readText()
        val release = build.indexOf("        release {")
        val level = build.indexOf("debugSymbolLevel = \"SYMBOL_TABLE\"")
        assertTrue(release >= 0 && level > release)
        assertTrue("inside the release block's ndk {}", build.lastIndexOf("ndk {", level) > release)
    }
}
