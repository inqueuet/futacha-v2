package com.valoser.futacha.architecture

import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * What a version of Android does is decided for a range of versions (`<`, `<=`, `>=`, `>`), never for the single versions
 * it was seen on: the keyboard's extra BACK was handled on 8.0 and 10 only, and 8.1 and 9 between them needed one BACK
 * more to close the search.
 */
class AndroidVersionRangeArchitectureTest {
    private val single = Regex(
        """SDK_INT\s*(?:==|!=|!?in\b)|(?:==|!=)\s*(?:android\.os\.)?(?:Build\.)?VERSION\.SDK_INT|\bwhen\s*\([^)]*\bSDK_INT\s*\)"""
    )

    private fun findings(code: String): List<String> = single.findAll(blankCommentsAndStrings(code)).map { it.value }.toList()

    @Test fun noVersionOfAndroidIsNamedAlone() {
        assertEquals(emptyList<String>(), ProductionCode.files.flatMap { file -> findings(file.text).map { "${file.nameWithExtension}: $it" } })
        assertTrue("the checks of the version are read", ProductionCode.files.sumOf { it.text.split("SDK_INT").size - 1 } > 40)
    }

    @Test fun theCheckFindsTheEarlierForms() {
        val earlier = """
            fun a() = Build.VERSION.SDK_INT == Build.VERSION_CODES.O || Build.VERSION.SDK_INT == Build.VERSION_CODES.Q
            fun b() = Build.VERSION.SDK_INT in setOf(26, 29)
            fun c() = 29 != Build.VERSION.SDK_INT
            fun d() = when (Build.VERSION.SDK_INT) { 26, 29 -> true; else -> false }
        """
        assertEquals(5, findings(earlier).size)
        assertEquals(emptyList<String>(), findings("fun a() = Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q && SDK_INT >= 28"))
    }
}
