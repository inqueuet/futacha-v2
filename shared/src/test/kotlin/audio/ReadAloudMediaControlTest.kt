package com.valoser.futacha.shared.audio

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReadAloudMediaControlTest {
    @AfterTest fun reset() = ReadAloudMediaControl.resetForTest()

    private fun handlers(log: MutableList<String>, name: String) = ReadAloudMediaControl.Handlers(
        onPlay = { log += "$name:play" }, onPause = { log += "$name:pause" }, onStop = { log += "$name:stop" },
        onNext = { log += "$name:next" }, onPrevious = { log += "$name:previous" }
    )

    @Test fun nothingRegisteredDispatchesNothing() {
        assertNull(ReadAloudMediaControl.current())
        assertFalse(ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Pause))
    }

    @Test fun commandsReachTheLatestRegistrationAndFallBackWhenItLeaves() {
        val log = mutableListOf<String>()
        val first = ReadAloudMediaControl.register(ReadAloudMediaControl.State("A"), handlers(log, "a"))
        val second = ReadAloudMediaControl.register(ReadAloudMediaControl.State("B"), handlers(log, "b"))
        ReadAloudMediaControl.Command.entries.forEach { assertTrue(ReadAloudMediaControl.dispatch(it)) }
        assertEquals(listOf("b:play", "b:pause", "b:stop", "b:next", "b:previous"), log)
        assertEquals("B", ReadAloudMediaControl.current()?.title)
        second.unregister()
        ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Next)
        assertEquals("a:next", log.last())
        first.unregister()
        assertNull(ReadAloudMediaControl.current())
    }

    @Test fun publishNotifiesOnlyForTheCurrentRegistration() {
        var calls = 0
        ReadAloudMediaControl.addListener { calls++ }
        val older = ReadAloudMediaControl.register(ReadAloudMediaControl.State("A"), handlers(mutableListOf(), "a"))
        val newer = ReadAloudMediaControl.register(ReadAloudMediaControl.State("B"), handlers(mutableListOf(), "b"))
        assertEquals(2, calls)
        older.publish(ReadAloudMediaControl.State("A", isPlaying = true))
        assertEquals(2, calls)
        newer.publish(ReadAloudMediaControl.State("B", isPlaying = true, index = 11, total = 80))
        assertEquals(3, calls)
        assertEquals("12／80", ReadAloudMediaControl.current()?.positionText)
        older.unregister()
        assertEquals(3, calls)
        newer.unregister()
        assertEquals(4, calls)
    }

    @Test fun positionIsHiddenUntilKnown() {
        assertNull(ReadAloudMediaControl.State("A").positionText)
        assertNull(ReadAloudMediaControl.State("A", index = 0, total = 0).positionText)
        assertEquals("1／1", ReadAloudMediaControl.State("A", index = 0, total = 1).positionText)
    }

    /** Audit 4: a screen that only has a thread open never takes the buttons from one that reads or is paused. */
    @Test fun anIdleScreenRegisteredLaterDoesNotTakeTheButtonsFromAReader() {
        val log = mutableListOf<String>()
        val reading = ReadAloudMediaControl.register(ReadAloudMediaControl.State("A", isPlaying = false), handlers(log, "a"))
        val idle = ReadAloudMediaControl.register(ReadAloudMediaControl.State("B", idle = true), handlers(log, "b"))
        assertEquals("A", ReadAloudMediaControl.current()?.title)
        ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Play)
        assertEquals("a:play", log.last())
        reading.unregister()
        assertEquals("B", ReadAloudMediaControl.current()?.title)
        ReadAloudMediaControl.dispatch(ReadAloudMediaControl.Command.Play)
        assertEquals("b:play", log.last())
        var calls = 0
        ReadAloudMediaControl.addListener { calls++ }
        idle.publish(ReadAloudMediaControl.State("B", isPlaying = true))
        assertEquals(1, calls)
    }
}
