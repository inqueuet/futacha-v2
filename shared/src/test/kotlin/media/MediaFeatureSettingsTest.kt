package com.valoser.futacha.shared.media

import com.valoser.futacha.shared.state.AppStateStore
import com.valoser.futacha.shared.state.BaseInMemoryPlatformStateStorage
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlin.test.*

class MediaFeatureSettingsTest {
    @Test fun missingMalformedAndFutureSettingsAreDisabled() {
        for (raw in listOf(null, "", "{broken", "null", "[]", "{\"version\":2,\"prompt_display_enabled\":true}")) {
            val settings = MediaFeatureSettings.decode(raw)
            MediaFeature.entries.forEach { assertFalse(settings.isEnabled(it), "Must be OFF: $raw") }
            assertFalse(settings.showAiLabels)
            assertFalse(settings.showInlinePrompt)
        }
    }

    @Test fun anUnreadableFieldFallsBackAloneInsteadOfDisablingEverything() {
        val unknownPlacement = MediaFeatureSettings.decode(
            "{\"prompt_display_enabled\":true,\"image_editor_enabled\":true,\"prompt_placement\":\"unknown\"}"
        )
        assertTrue(unknownPlacement.isEnabled(MediaFeature.PROMPT))
        assertTrue(unknownPlacement.isEnabled(MediaFeature.IMAGE_EDITOR))
        assertEquals(PromptPlacement.LABELS_AND_INLINE, unknownPlacement.promptPlacement)

        val wrongType = MediaFeatureSettings.decode(
            "{\"version\":1,\"prompt_display_enabled\":\"yes\",\"video_editor_enabled\":true,\"prompt_placement\":\"labels_only\"}"
        )
        assertFalse(wrongType.isEnabled(MediaFeature.PROMPT))
        assertTrue(wrongType.isEnabled(MediaFeature.VIDEO_EDITOR))
        assertEquals(PromptPlacement.LABELS_ONLY, wrongType.promptPlacement)
    }

    // Audit D06: saved bytes from an earlier version, each field holding a value no other field has, read back field
    // by field. A round trip alone passes when two fields swap their serial names.
    @Test fun savedBytesFromAnEarlierVersionReadBackFieldByField() {
        for ((saved, placement) in listOf("inline_only" to PromptPlacement.INLINE_ONLY,
            "labels_only" to PromptPlacement.LABELS_ONLY, "labels_and_inline" to PromptPlacement.LABELS_AND_INLINE)) {
            val settings = MediaFeatureSettings.decode(
                "{\"version\":1,\"prompt_display_enabled\":true,\"image_editor_enabled\":false," +
                    "\"video_editor_enabled\":true,\"prompt_placement\":\"$saved\"}"
            )
            assertEquals(MediaFeatureSettings(version = 1, promptDisplayEnabled = true, imageEditorEnabled = false,
                videoEditorEnabled = true, promptPlacement = placement), settings)
        }
        val imageOnly = MediaFeatureSettings.decode("{\"version\":1,\"image_editor_enabled\":true}")
        assertEquals(MediaFeatureSettings(imageEditorEnabled = true), imageOnly)
    }

    @Test fun roundTripKeepsIndependentTogglesAndPlacement() {
        val settings = MediaFeatureSettings(promptDisplayEnabled = true, videoEditorEnabled = true,
            promptPlacement = PromptPlacement.INLINE_ONLY)
        assertEquals(settings, MediaFeatureSettings.decode(MediaFeatureSettings.encode(settings)))
        assertFalse(settings.showAiLabels)
        assertTrue(settings.showInlinePrompt)
        assertFalse(settings.isEnabled(MediaFeature.IMAGE_EDITOR))
        assertTrue(settings.isEnabled(MediaFeature.VIDEO_EDITOR))
        val labels = settings.copy(promptPlacement = PromptPlacement.LABELS_ONLY)
        assertTrue(labels.showAiLabels)
        assertFalse(labels.showInlinePrompt)
        assertFalse(labels.copy(promptDisplayEnabled = false).showAiLabels)
    }

    @Test fun concurrentUpdatesPreserveOtherTogglesAndSurviveStoreRecreation(): Unit = runBlocking {
        val storage = BaseInMemoryPlatformStateStorage()
        val store = AppStateStore(storage)
        assertEquals(MediaFeatureSettings.Disabled, store.mediaFeatureSettings.first())
        coroutineScope {
            launch { store.updateMediaFeatureSettings { it.copy(promptDisplayEnabled = true) } }
            launch { store.updateMediaFeatureSettings { it.copy(imageEditorEnabled = true) } }
            launch { store.updateMediaFeatureSettings { it.copy(videoEditorEnabled = true) } }
        }
        val restored = AppStateStore(storage).mediaFeatureSettings.first()
        MediaFeature.entries.forEach { assertTrue(restored.isEnabled(it)) }
        store.updateMediaFeatureSettings { it.copy(promptDisplayEnabled = false) }
        assertTrue(store.mediaFeatureSettings.first().imageEditorEnabled)
        assertFalse(store.mediaFeatureSettings.first().promptDisplayEnabled)
    }

    @Test fun failedWriteDoesNotPublishAnEnabledSetting(): Unit = runBlocking {
        val storage = object : BaseInMemoryPlatformStateStorage() {
            override suspend fun updateMediaFeatureSettingsJson(value: String) { error("failed") }
        }
        val store = AppStateStore(storage)
        assertFailsWith<IllegalStateException> { store.updateMediaFeatureSettings { it.copy(promptDisplayEnabled = true) } }
        assertEquals(MediaFeatureSettings.Disabled, store.mediaFeatureSettings.first())
    }

    /** Another version's settings: shown off, and a switch pressed keeps the stored text as it was. */
    @Test fun settingsOfAnotherFormatAreKeptWhenASwitchIsPressed(): Unit = runBlocking {
        val others = listOf(
            "{\"version\":2,\"prompt_display_enabled\":true,\"new_field\":[1,2]}",
            "{\"version\":\"1\",\"prompt_display_enabled\":true}",
            "{\"version\":{\"major\":1},\"prompt_display_enabled\":true}",
            "{\"version\":1.5,\"image_editor_enabled\":true}",
            "{\"version\":null,\"video_editor_enabled\":true}",
            "{\"version\":true,\"prompt_display_enabled\":true}",
            "{\"version\":2,\"version\":1,\"prompt_display_enabled\":true}",
            "{\"version\":1,\"prompt_display_enabled\":false,\"prompt_display_enabled\":true}",
        )
        for (stored in others) {
            val storage = BaseInMemoryPlatformStateStorage()
            storage.updateMediaFeatureSettingsJson(stored)
            val store = AppStateStore(storage)
            assertEquals(MediaFeatureSettingsRead.OtherFormat, MediaFeatureSettings.read(stored), stored)
            MediaFeature.entries.forEach { assertFalse(store.mediaFeatureSettings.first().isEnabled(it), stored) }
            for (change in listOf<(MediaFeatureSettings) -> MediaFeatureSettings>(
                { it.copy(promptDisplayEnabled = true) }, { it.copy(imageEditorEnabled = false) }, { it.copy(promptPlacement = PromptPlacement.LABELS_ONLY) }
            )) {
                assertFailsWith<MediaFeatureSettingsKeptException>(stored) { store.updateMediaFeatureSettings(change) }
            }
            assertEquals(stored, storage.mediaFeatureSettingsJson.first(), "kept as written")
        }
    }

    /** Nothing readable stored (missing, or text that is not a JSON object): a switch writes this build's settings. */
    @Test fun nothingReadableIsWrittenOverByASwitch(): Unit = runBlocking {
        for (stored in listOf(null, "", "{broken", "null", "[]", "\"text\"")) {
            val storage = BaseInMemoryPlatformStateStorage()
            if (stored != null) storage.updateMediaFeatureSettingsJson(stored)
            val store = AppStateStore(storage)
            assertEquals(MediaFeatureSettingsRead.NothingReadable, MediaFeatureSettings.read(stored), "$stored")
            store.updateMediaFeatureSettings { it.copy(imageEditorEnabled = true) }
            assertEquals(MediaFeatureSettings(imageEditorEnabled = true), store.mediaFeatureSettings.first(), "$stored")
        }
    }

    /** Each switch given every wrong JSON type is off, and the other switches, given true, stay on. */
    @Test fun aSwitchOfTheWrongTypeIsOffAndTheOthersKeepTheirValues() {
        val switches = listOf("prompt_display_enabled" to MediaFeature.PROMPT, "image_editor_enabled" to MediaFeature.IMAGE_EDITOR,
            "video_editor_enabled" to MediaFeature.VIDEO_EDITOR)
        val wrong = listOf("\"true\"", "1", "{}", "[true]", "null", "\"yes\"")
        var cases = 0
        for ((name, feature) in switches) for (value in wrong) for (version in listOf("", "\"version\":1,")) {
            val others = switches.filter { it.first != name }.joinToString(",") { "\"${it.first}\":true" }
            val raw = "{$version\"$name\":$value,$others,\"prompt_placement\":\"labels_only\"}"
            val read = assertIs<MediaFeatureSettingsRead.Readable>(MediaFeatureSettings.read(raw), raw)
            assertFalse(read.shown.isEnabled(feature), raw)
            switches.filter { it.first != name }.forEach { assertTrue(read.shown.isEnabled(it.second), raw) }
            assertEquals(PromptPlacement.LABELS_ONLY, read.shown.promptPlacement, raw)
            cases++
        }
        assertEquals(36, cases)
        // A placement that is not a string is the default.
        assertEquals(PromptPlacement.LABELS_AND_INLINE, MediaFeatureSettings.decode("{\"prompt_placement\":[\"labels_only\"]}").promptPlacement)
    }

    /** Until the settings are read a feature is neither on nor off, and gives no permit; then each is told apart. */
    @Test fun notReadIsNotOff(): Unit = runBlocking {
        val gate = MediaFeatureGate()
        for (feature in MediaFeature.entries) {
            assertEquals(MediaFeatureSwitch.NOT_READ, gate.switchOf(feature))
            assertNull(gate.permit(feature))
        }
        gate.update(MediaFeatureSettings.Disabled)
        for (feature in MediaFeature.entries) assertEquals(MediaFeatureSwitch.OFF, gate.switchOf(feature))
        gate.update(MediaFeatureSettings.Disabled.copy(imageEditorEnabled = true))
        assertEquals(MediaFeatureSwitch.ON, gate.switchOf(MediaFeature.IMAGE_EDITOR))
        assertEquals(MediaFeatureSwitch.OFF, gate.switchOf(MediaFeature.VIDEO_EDITOR))
    }

    @Test fun offThenOnDoesNotReviveOldCopyOrEditPermits() {
        val gate = MediaFeatureGate()
        assertNull(gate.permit(MediaFeature.PROMPT))
        gate.update(MediaFeatureSettings(promptDisplayEnabled = true, imageEditorEnabled = true))
        val prompt = assertNotNull(gate.permit(MediaFeature.PROMPT))
        val editor = assertNotNull(gate.permit(MediaFeature.IMAGE_EDITOR))
        gate.update(MediaFeatureSettings(imageEditorEnabled = true))
        assertFalse(gate.isCurrent(prompt))
        assertTrue(gate.isCurrent(editor))
        gate.update(MediaFeatureSettings(promptDisplayEnabled = true, imageEditorEnabled = true))
        assertFalse(gate.isCurrent(prompt))
        assertTrue(gate.isCurrent(editor))
        assertFalse(MediaFeatureGate().isCurrent(editor))
    }

    @Test fun offStartsNoWorkAndCancelsOnlyPromptConsumer(): Unit = runBlocking {
        val gate = MediaFeatureGate()
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        var starts = 0
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.permits(MediaFeature.PROMPT).collectLatest { permit ->
                if (permit != null) {
                    starts++
                    started.complete(Unit)
                    try { awaitCancellation() } finally { cancelled.complete(Unit) }
                }
            }
        }
        try {
            yield()
            assertEquals(0, starts)
            gate.update(MediaFeatureSettings(promptDisplayEnabled = true, imageEditorEnabled = true))
            withTimeout(5000) { started.await() }
            gate.update(MediaFeatureSettings(promptDisplayEnabled = true, imageEditorEnabled = false))
            yield()
            assertFalse(cancelled.isCompleted, "An unrelated editor toggle must not restart prompt parsing")
            gate.update(MediaFeatureSettings.Disabled)
            withTimeout(5000) { cancelled.await() }
            assertEquals(1, starts)
        } finally { collector.cancelAndJoin() }
    }
}
