package com.valoser.futacha

import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.valoser.futacha.shared.testing.letTimePass
import com.valoser.futacha.shared.ui.rememberUrlLauncher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class UrlLauncherInstrumentedTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()
    private var url by mutableStateOf("")

    @Test
    fun rememberUrlLauncher_launchesMailtoWithSendToIntent() = recordingStartedIntents { started ->
        showLauncher()
        launch("mailto:admin@valoser.com?subject=test")
        rule.waitUntil(5_000) { started.seen.isNotEmpty() }
        val intent = started.seen.single()
        assertEquals(Intent.ACTION_SENDTO, intent.action)
        assertEquals("mailto:admin@valoser.com?subject=test", intent.dataString)
    }

    @Test
    fun rememberUrlLauncher_launchesHttpsWithBrowsableViewIntent() = recordingStartedIntents { started ->
        showLauncher()
        launch("https://example.com/path")
        rule.waitUntil(5_000) { started.seen.isNotEmpty() }
        val intent = started.seen.single()
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("https://example.com/path", intent.dataString)
        assertEquals(setOf(Intent.CATEGORY_BROWSABLE), intent.categories)
    }

    /** The same launcher then opens an address: the button, the launcher and the record all work, only the blank opened nothing. */
    @Test
    fun rememberUrlLauncher_ignoresBlankInput() = recordingStartedIntents { started ->
        showLauncher()
        launch("   ")
        rule.letTimePass(500)
        assertEquals(emptyList<String>(), started.seen.map { it.toString() })
        launch("https://example.com/after")
        rule.waitUntil(5_000) { started.seen.isNotEmpty() }
        assertEquals("https://example.com/after", started.seen.single().dataString)
    }

    private fun launch(address: String) {
        rule.runOnIdle { url = address }
        rule.onNodeWithText("Launch").performClick()
    }

    private fun showLauncher() {
        rule.setContent {
            val launcher = rememberUrlLauncher()
            Button(onClick = { launcher(url) }) {
                Text("Launch")
            }
        }
    }
}
