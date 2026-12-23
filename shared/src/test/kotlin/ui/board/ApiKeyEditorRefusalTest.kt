package com.valoser.futacha.shared.ui.board

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import com.valoser.futacha.shared.ai.AiConnectionStorage
import com.valoser.futacha.shared.ai.AiConnectionStore
import com.valoser.futacha.shared.ui.maskedInputRefusal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * An API key pasted over the limit is refused whole and told under the masked field, and nothing is saved until the
 * key is entered again: before, the refusal was silent, and saving an existing entry kept its old key (a blank key
 * means "keep"), which the person, unable to see the masked field, took for the new one.
 */
@RunWith(RobolectricTestRunner::class)
class ApiKeyEditorRefusalTest {
    @get:Rule val compose = createComposeRule()

    private class Storage : AiConnectionStorage {
        var data: String? = null
        override fun read() = data
        override fun write(value: String) { data = value }
    }

    private val tooLong = "k".repeat(1025)
    private val refusal = maskedInputRefusal(1024)

    private fun open(store: AiConnectionStore) {
        compose.setContent { com.valoser.futacha.shared.ui.WithTestLastingWork { MaterialTheme { OpenAiApiManagementScreen(store) { } } }}
        compose.waitForIdle()
    }

    @Test fun aNewKeyPastedOverTheLimitIsToldAndNotSaved() {
        val storage = Storage()
        val store = runBlocking { AiConnectionStore(storage).also { it.load() } }
        open(store)
        compose.onNodeWithTag("api-add").performClick()
        compose.onNodeWithTag("api-name").performTextInput("個人用")
        compose.onNodeWithTag("openai-api-key").performTextInput(tooLong)
        compose.onNodeWithText(refusal).assertExists()
        compose.onNodeWithTag("api-editor-save").assertIsNotEnabled()
        compose.onNodeWithTag("openai-api-key").performTextReplacement("test-key-new")
        compose.onNodeWithText(refusal).assertDoesNotExist()
        compose.onNodeWithTag("api-editor-save").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { store.state.value.apiKeys.size == 1 }
        assertFalse("the key itself is never put into what is shown", refusal.contains("k".repeat(8)))
    }

    @Test fun anExistingKeyIsNotKeptSilentlyWhenTheNewOneIsRefused() {
        val storage = Storage()
        val store = runBlocking {
            AiConnectionStore(storage).also { it.load(); it.saveApiKey(null, "個人用", "test-key-old") }
        }
        val entry = store.state.value.apiKeys.single()
        open(store)
        compose.onNodeWithTag("api-edit-${entry.id}").performClick()
        compose.onNodeWithTag("openai-api-key").performTextInput(tooLong)
        compose.onNodeWithText(refusal).assertExists()
        // Blank would mean "keep the old key": the refused paste must not save that.
        compose.onNodeWithTag("api-editor-save").assertIsNotEnabled()
        compose.onNodeWithTag("openai-api-key").performTextReplacement("test-key-new")
        compose.onNodeWithTag("api-editor-save").assertIsEnabled().performClick()
        compose.waitUntil(5_000) { store.state.value.apiKeys.single().maskedKey != entry.maskedKey }
        assertEquals(1, store.state.value.apiKeys.size)
    }
}
