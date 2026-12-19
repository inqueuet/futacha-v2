package com.valoser.futacha.shared.media

import com.valoser.futacha.shared.util.firstRepeatedJsonKey
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

internal const val MEDIA_FEATURE_SETTINGS_KEY = "media_feature_settings_v1"

@Serializable
enum class PromptPlacement {
    @SerialName("labels_and_inline") LABELS_AND_INLINE,
    @SerialName("labels_only") LABELS_ONLY,
    @SerialName("inline_only") INLINE_ONLY
}

@Serializable
data class MediaFeatureSettings(
    val version: Int = 1,
    @SerialName("prompt_display_enabled") val promptDisplayEnabled: Boolean = false,
    @SerialName("image_editor_enabled") val imageEditorEnabled: Boolean = false,
    @SerialName("video_editor_enabled") val videoEditorEnabled: Boolean = false,
    @SerialName("prompt_placement") val promptPlacement: PromptPlacement = PromptPlacement.LABELS_AND_INLINE
) {
    val showAiLabels: Boolean get() = version == 1 && promptDisplayEnabled && promptPlacement != PromptPlacement.INLINE_ONLY
    val showInlinePrompt: Boolean get() = version == 1 && promptDisplayEnabled && promptPlacement != PromptPlacement.LABELS_ONLY

    fun isEnabled(feature: MediaFeature): Boolean = version == 1 && when (feature) {
        MediaFeature.PROMPT -> promptDisplayEnabled
        MediaFeature.IMAGE_EDITOR -> imageEditorEnabled
        MediaFeature.VIDEO_EDITOR -> videoEditorEnabled
    }

    companion object {
        val Disabled = MediaFeatureSettings()
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        /** What is shown: [read]'s settings. */
        fun decode(value: String?): MediaFeatureSettings = read(value).shown

        /**
         * Reads the stored settings and says whether a change may be written over them.
         *
         * - Nothing stored, or text that is not a JSON object: nothing readable is there, everything off, a change writes.
         * - Version 1 (or no version, as the first build wrote): each field on its own. A field of the wrong JSON type (a
         *   string "true" for a switch) is off; an unknown placement is the default; the other fields keep their values.
         * - Any other version, or a version that is not a plain number: a format this build does not know. Everything is
         *   off, and a change is refused, so the stored text is kept for the build that wrote it (re-audit: the next switch
         *   turned it into version 1 with every default).
         */
        fun read(value: String?): MediaFeatureSettingsRead {
            val root = value?.let { runCatching { json.parseToJsonElement(it) }.getOrNull() } as? JsonObject
                ?: return MediaFeatureSettingsRead.NothingReadable
            // A key twice ("version" 2 then 1): which copy counts cannot be told, so it is kept as written.
            if (firstRepeatedJsonKey(value) != null) return MediaFeatureSettingsRead.OtherFormat
            val version = root["version"]
            if (version != null) {
                val number = (version as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                if (number != 1) return MediaFeatureSettingsRead.OtherFormat
            }
            fun flag(name: String): Boolean = (root[name] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull ?: false
            val placementName = (root["prompt_placement"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
            val placement = PromptPlacement.entries.firstOrNull { entry ->
                runCatching { json.encodeToString(PromptPlacement.serializer(), entry) }.getOrNull() == "\"$placementName\""
            } ?: PromptPlacement.LABELS_AND_INLINE
            return MediaFeatureSettingsRead.Readable(MediaFeatureSettings(
                version = 1,
                promptDisplayEnabled = flag("prompt_display_enabled"),
                imageEditorEnabled = flag("image_editor_enabled"),
                videoEditorEnabled = flag("video_editor_enabled"),
                promptPlacement = placement
            ))
        }
        fun encode(settings: MediaFeatureSettings): String {
            require(settings.version == 1)
            return json.encodeToString(settings)
        }
    }
}

enum class MediaFeature { PROMPT, IMAGE_EDITOR, VIDEO_EDITOR }

/** The stored media settings as read: what is shown, and whether a change may be written over them. */
sealed interface MediaFeatureSettingsRead {
    val shown: MediaFeatureSettings

    /** Nothing readable is stored: everything off, and a change writes. */
    data object NothingReadable : MediaFeatureSettingsRead { override val shown get() = MediaFeatureSettings.Disabled }

    /** This build's format. */
    data class Readable(override val shown: MediaFeatureSettings) : MediaFeatureSettingsRead

    /** Another build's format: everything off, and kept as it is (a change is refused). */
    data object OtherFormat : MediaFeatureSettingsRead { override val shown get() = MediaFeatureSettings.Disabled }
}

/** A change refused because the stored settings are in a format this build does not write over. */
class MediaFeatureSettingsKeptException : IllegalStateException("the media settings were written by another version")
