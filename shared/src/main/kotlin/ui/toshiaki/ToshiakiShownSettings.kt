package com.valoser.futacha.shared.ui.toshiaki

/**
 * How the settings screen shows a setting it saves: each save says it (`saveShownSetting`), so a failed save cannot leave
 * the screen showing a value that was not stored. The screen showed a switch or an address as changed at once and only
 * said a failed save, so the screen and what the app used disagreed (a cache switch shown OFF that was still ON).
 */
internal sealed interface ToshiakiShownSetting {
    /** The screen reads the store's value itself: a failed save changes nothing shown. */
    data object FromStore : ToshiakiShownSetting

    /** The screen changes its copy only once the save went through (in the save's own block): nothing to put back. */
    data object AfterSave : ToshiakiShownSetting

    /** The screen's copy in its saved values, under the entry's [displayKey]: put back from the store's value. */
    data class SavedValue(val displayKey: String) : ToshiakiShownSetting

    /** Another copy the screen holds: [putBack] sets it from the store's values (what was committed). */
    class Copy(val putBack: (Map<String, String>) -> Unit) : ToshiakiShownSetting
}

/**
 * The latest change asked for each setting key. A failed save puts the screen back only while it is still the latest
 * change of its keys: an earlier save that fails after a later one was asked leaves the later one shown, and a later
 * one that fails goes back to what the store holds then (which includes any earlier save that went through).
 */
internal class ToshiakiShownSettingSaves {
    private val latest = HashMap<String, Long>()
    private var next = 0L

    /** Called when the person changes the setting: the change's ticket. */
    @Synchronized
    fun ask(keys: Set<String>): Long {
        val ticket = ++next
        keys.forEach { latest[it] = ticket }
        return ticket
    }

    /** Whether no later change of any of [keys] was asked since [ticket]. */
    @Synchronized
    fun isLatest(keys: Set<String>, ticket: Long): Boolean = keys.all { latest[it] == ticket }
}

/** The saved values after putting back [displayKey] from the store's [committed] preferences. */
internal fun toshiakiSavedValuesPutBack(
    savedValues: Map<String, String>,
    displayKey: String,
    committedValues: Map<String, String>,
): Map<String, String> {
    val value = committedValues[displayKey]
    return if (value == null) savedValues - displayKey else savedValues + (displayKey to value)
}
