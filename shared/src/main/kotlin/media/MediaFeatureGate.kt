package com.valoser.futacha.shared.media

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Recheck immediately before publishing a result, copying text or exporting an edit. */
class MediaFeaturePermit internal constructor(
    internal val owner: MediaFeatureGate,
    val feature: MediaFeature,
    internal val generation: Long
)

/** "Not read" is no "off": work kept for the person is given up only for an [OFF] that was read. */
enum class MediaFeatureSwitch { NOT_READ, ON, OFF }

/** Independent feature generations prevent one setting from cancelling another feature. */
class MediaFeatureGate {
    private data class State(
        /** Null until the stored settings have been read: "off" is not known yet. */
        val read: MediaFeatureSettings? = null,
        val generations: Map<MediaFeature, Long> = MediaFeature.entries.associateWith { 0L }
    ) {
        val settings: MediaFeatureSettings get() = read ?: MediaFeatureSettings.Disabled
    }
    private val state = MutableStateFlow(State())

    /** This gate's own mark: a permit saved by another gate (one of an ended process) is never taken for its own. */
    private val issuer = java.util.UUID.randomUUID().toString()

    /** [permit] as text to keep in saved state (a picker's purpose), for [decode]. */
    fun encode(permit: MediaFeaturePermit): String = "$issuer:${permit.feature.name}:${permit.generation}"

    /** The permit [text] ([encode]) was, still current; null when another gate made it, it is stale, or not one. */
    fun decode(text: String?): MediaFeaturePermit? {
        val parts = text?.split(':') ?: return null
        if (parts.size != 3 || parts[0] != issuer) return null
        val feature = MediaFeature.entries.firstOrNull { it.name == parts[1] } ?: return null
        val generation = parts[2].toLongOrNull() ?: return null
        return MediaFeaturePermit(this, feature, generation).takeIf(::isCurrent)
    }

    /**
     * The permit for what a picker that was opened with [text] ([encode]) brought back: the same one while it is still
     * current, or, when the process ended behind the picker, a new one of this process. Waits until the settings are
     * read. Null when the feature is off, or was turned off meanwhile: the caller says so to the person.
     */
    suspend fun permitForPicked(text: String?, feature: MediaFeature): MediaFeaturePermit? {
        val _ = state.first { it.read != null }
        val ofThisProcess = text?.startsWith("$issuer:") ?: return null
        return if (ofThisProcess) decode(text)?.takeIf { it.feature == feature } else permit(feature)
    }

    fun update(settings: MediaFeatureSettings) {
        state.update { old ->
            val generations = old.generations.mapValues { (feature, generation) ->
                val changed = old.settings.isEnabled(feature) != settings.isEnabled(feature) ||
                    (feature == MediaFeature.PROMPT && old.settings.promptPlacement != settings.promptPlacement)
                if (changed) generation + 1 else generation
            }
            State(settings, generations)
        }
    }

    /** Whether [feature] is on, off, or not known yet: the settings have not been read since the process began. */
    fun switchOf(feature: MediaFeature): MediaFeatureSwitch = state.value.switchOf(feature)

    fun switches(feature: MediaFeature): Flow<MediaFeatureSwitch> = state.map { it.switchOf(feature) }.distinctUntilChanged()

    private fun State.switchOf(feature: MediaFeature): MediaFeatureSwitch = when (read?.isEnabled(feature)) {
        null -> MediaFeatureSwitch.NOT_READ
        true -> MediaFeatureSwitch.ON
        false -> MediaFeatureSwitch.OFF
    }

    fun permit(feature: MediaFeature): MediaFeaturePermit? = state.value.let {
        if (it.settings.isEnabled(feature)) MediaFeaturePermit(this, feature, it.generations.getValue(feature)) else null
    }

    fun isCurrent(permit: MediaFeaturePermit): Boolean = state.value.let {
        permit.owner === this && it.settings.isEnabled(permit.feature) &&
            it.generations.getValue(permit.feature) == permit.generation
    }

    /** collectLatest cancels only this feature's work on OFF or placement changes. */
    fun permits(feature: MediaFeature): Flow<MediaFeaturePermit?> = state
        .map { it.settings.isEnabled(feature) to it.generations.getValue(feature) }
        .distinctUntilChanged()
        .map { (enabled, generation) -> if (enabled) MediaFeaturePermit(this, feature, generation) else null }
}
