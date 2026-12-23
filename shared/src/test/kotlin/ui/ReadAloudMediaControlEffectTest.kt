package com.valoser.futacha.shared.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.valoser.futacha.shared.audio.ReadAloudMediaControl
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** 9-4: a screen is behind the media buttons only while it reads or is paused, and its latest state is shown. */
@RunWith(RobolectricTestRunner::class)
class ReadAloudMediaControlEffectTest {
    @get:Rule val compose = createComposeRule()

    @AfterTest fun reset() = ReadAloudMediaControl.resetForTest()

    @Test fun registersWhileReadingPublishesAndLeaves() {
        var state by mutableStateOf<ReadAloudMediaControl.State?>(null)
        var shown by mutableStateOf(true)
        val log = mutableListOf<String>()
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork {
            if (shown) ReadAloudMediaControlEffect("thread", { state },
                onPlay = { log += "play" }, onPause = { log += "pause" }, onStop = { log += "stop" },
                onNext = { log += "next" }, onPrevious = { log += "previous" })
        }}
        compose.waitForIdle()
        assertNull(ReadAloudMediaControl.current())
        state = ReadAloudMediaControl.State("題", isPlaying = true, index = 0, total = 3)
        compose.waitForIdle()
        assertEquals("1／3", ReadAloudMediaControl.current()?.positionText)
        state = state!!.copy(index = 1)
        compose.waitForIdle()
        assertEquals("2／3", ReadAloudMediaControl.current()?.positionText)
        compose.runOnIdle { ReadAloudMediaControl.Command.entries.forEach { ReadAloudMediaControl.dispatch(it) } }
        assertEquals(listOf("play", "pause", "stop", "next", "previous"), log)
        state = null
        compose.waitForIdle()
        assertNull(ReadAloudMediaControl.current())
        state = ReadAloudMediaControl.State("題", isPlaying = false)
        compose.waitForIdle()
        assertEquals(false, ReadAloudMediaControl.current()?.isPlaying)
        shown = false
        compose.waitForIdle()
        assertNull(ReadAloudMediaControl.current())
    }
}
