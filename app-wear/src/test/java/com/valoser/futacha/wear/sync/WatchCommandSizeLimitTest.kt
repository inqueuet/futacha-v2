package com.valoser.futacha.wear.sync

import com.valoser.futacha.shared.watch.WatchCommand
import com.valoser.futacha.shared.watch.WatchCommandType
import kotlinx.serialization.json.Json
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

// Audit 07: the size check's result now reaches the screen and stops the phone app from being brought up.
class WatchCommandSizeLimitTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test fun aCommandOverTheLimitIsNotEncodedForSending() {
        val huge = WatchCommand(type = WatchCommandType.OpenThreadOnPhone, boardUrl = "https://may.2chan.net/b/",
            threadId = "1".repeat(WATCH_COMMAND_PAYLOAD_MAX_BYTES), commandId = "wear-1-1")
        assertNull(encodeWatchCommandWithinLimit(json, huge))
    }

    @Test fun aNormalCommandIsEncodedWithThisBuildsVersion() {
        val payload = encodeWatchCommandWithinLimit(json, WatchCommand(type = WatchCommandType.Refresh, commandId = "wear-1-2"))
        assertNotNull(payload)
        assertTrue(payload!!.decodeToString().contains("protocolVersion"))
    }
}
