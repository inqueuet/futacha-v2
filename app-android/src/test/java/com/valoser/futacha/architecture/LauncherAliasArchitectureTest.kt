package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The launcher entries' states are read and written only by `LauncherAliases.kt`, which measures them each time and
 * answers what it did. Before 2026-12-15 the icon setting, the mode switch and the benchmark receiver each wrote them.
 */
class LauncherAliasArchitectureTest {
    private val use = Regex("""\b(setComponentEnabledSetting|setComponentEnabledSettings|getComponentEnabledSetting)\s*\(""")

    private fun uses(text: String) = use.findAll(blankCommentsAndStrings(text)).count()

    @Test fun onlyThePartReadsOrWritesComponentStates() {
        val found = ProductionCode.files.filter { it.nameWithExtension != "LauncherAliases.kt" && uses(it.text) > 0 }.map { it.nameWithExtension }
        assertEquals("component states read or written outside LauncherAliases.kt", emptyList<String>(), found)
        assertTrue("the part is found", ProductionCode.files.any { it.nameWithExtension == "LauncherAliases.kt" && uses(it.text) >= 3 })
    }

    @Test fun theCheckFindsTheEarlierForms() {
        assertEquals(2, uses("pm.setComponentEnabledSetting(c, s, f)\nif (pm.getComponentEnabledSetting(c) != s) Unit"))
        assertEquals(0, uses("// pm.setComponentEnabledSettings(list)"))
    }
}
