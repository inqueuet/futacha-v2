package com.valoser.futacha.shared.network.aimoge

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class AimogeUserAgentTest {
    @AfterTest fun reset() { AimogeAppVersion.value = "" }

    @Test fun clientsMadeWithoutAVersionSendTheAppsVersion() {
        assertEquals("futacha/unknown", aimogeUserAgent(""))
        AimogeAppVersion.value = "14.9"
        assertEquals("futacha/14.9", aimogeUserAgent(""))
        assertEquals("futacha/15.0", aimogeUserAgent("15.0"))
    }
}
