package com.valoser.futacha.shared.audio.voicevox

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Gemini 12-07 whole-code audit (backlog UI-01): the JNI glue must not hand a NULL class to ThrowNew (FindClass fails
 * under memory pressure) nor call GetStringUTFChars again while the previous call's OutOfMemoryError is pending; both
 * are illegal JNI and CheckJNI aborts. The C file has no host test of its own, so its shape is kept here.
 */
class VoicevoxJniSourceTest {
    private val source = File("src/nativeInterop/voicevox/FutachaVoicevoxJni.c").readText()

    @Test fun everyThrowGoesThroughTheNullCheckedHelper() {
        assertFalse("ThrowNew(env, (*env)->FindClass" in source, "a ThrowNew on an unchecked FindClass")
        assertEquals(1, Regex("""->ThrowNew\(""").findAll(source).count(), "only throw_new throws")
        assertTrue("if (type) { (*env)->ThrowNew" in source)
    }

    @Test fun theOpenStringsAreTakenOneAtATime() {
        assertTrue("if (a) b = (*env)->GetStringUTFChars(env, runtime, NULL);" in source)
        assertTrue("if (b) c = (*env)->GetStringUTFChars(env, dictionary, NULL);" in source)
        assertTrue("if (c) d = (*env)->GetStringUTFChars(env, model, NULL);" in source)
    }
}
