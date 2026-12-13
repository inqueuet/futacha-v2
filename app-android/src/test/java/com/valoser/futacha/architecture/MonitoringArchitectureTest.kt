package com.valoser.futacha.architecture

import com.lemonappdev.konsist.api.Konsist
import com.valoser.futacha.architecture.AttachmentSanitizationArchitectureTest.Companion.blankCommentsAndStrings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Every process of every app is watched in a debug build: the main thread's disk and network use (StrictMode). The AI
 * process returned before StrictMode was installed, and the watch app had none, so neither was ever watched (the list
 * of what the watches do not see is in docs/v2-phase14-result.md).
 */
class MonitoringArchitectureTest {
    private val applications by lazy {
        Konsist.scopeFromProduction().files.filter { file ->
            Regex("""class\s+\w+\s*(\([^)]*\))?\s*:\s*(android\.app\.)?Application\s*\(""").containsMatchIn(file.text)
        }
    }

    @Test fun everyApplicationInstallsStrictMode() {
        val names = applications.map { it.name }
        assertTrue("the phone's and the watch's Application were found: $names", "FutachaApplication" in names && "FutachaWearApplication" in names)
        val unwatched = applications.filter { "StrictMode.setThreadPolicy" !in it.text }.map { it.name }
        assertEquals("Applications that never install StrictMode", emptyList<String>(), unwatched)
    }

    /** A process that leaves onCreate early (the light AI process) installs it before it leaves. */
    @Test fun anEarlyReturnFromStartIsWatchedToo() {
        val phone = applications.single { it.name == "FutachaApplication" }
        val code = blankCommentsAndStrings(phone.text)
        val early = Regex("""if\s*\(\s*isLightweightWorkerProcess\(\)\s*\)\s*\{([^}]*)\}""").find(code)
        assertTrue("the light process's early return was found", early != null)
        assertTrue("the light process installs StrictMode before it returns", "configureDebugStrictMode()" in early!!.groupValues[1])
    }
}
