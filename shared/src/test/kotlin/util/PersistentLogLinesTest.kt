package com.valoser.futacha.shared.util

import kotlin.test.Test
import kotlin.test.assertEquals

/** Audit 2026-12-08 S16-03: the last crash's record was stored as one line, its whole stack trace joined by spaces. */
class PersistentLogLinesTest {
    @Test fun aCrashKeepsItsLines() {
        val crash = "FATAL EXCEPTION: main\njava.lang.IllegalStateException: x\n\tat a.b.C.d(C.kt:1)\n"
        assertEquals(
            "CRASH [Android] FATAL EXCEPTION: main\n" +
                "CRASH [Android] java.lang.IllegalStateException: x\n" +
                "CRASH [Android] \tat a.b.C.d(C.kt:1)\n",
            formatPersistentLogLines("CRASH", "Android", crash)
        )
    }

    @Test fun aOneLineMessageIsAsBefore() {
        assertEquals(formatPersistentLogLine("ERROR", "T", "x"), formatPersistentLogLines("ERROR", "T", "x"))
    }
}
