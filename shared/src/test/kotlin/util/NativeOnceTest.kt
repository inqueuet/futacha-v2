package com.valoser.futacha.shared.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** A native load that failed is tried again (an object's initializer was never run again); one that worked is kept. */
class NativeOnceTest {
    @Test fun aFailureIsNotKeptAndASuccessIs() {
        var tries = 0
        val once = NativeOnce {
            tries++
            if (tries == 1) throw UnsatisfiedLinkError("library libonnxruntime.so not found")
            Any()
        }
        val first = runCatching { once.get() }.exceptionOrNull()
        assertTrue(first is UnsatisfiedLinkError)
        val made = once.get()
        assertSame(made, once.get())
        assertEquals(2, tries)
    }
}
