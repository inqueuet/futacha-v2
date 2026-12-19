package com.valoser.futacha.shared.ui.board

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.ui.isDefaultManualSaveRoot

/** What is told when a folder comes back for a save that no longer waits for it: the folder is set, nothing was saved. */
internal const val MANUAL_SAVE_NOT_DONE_NOTICE = "保存先を設定しました。保存はまだしていません。もう一度保存してください。"

/**
 * The save that waits for a folder, under a number of its own that goes with the picker (saved with the wait, so it
 * outlives the screen being made again). A save is a function and cannot be saved: a folder that comes back with a
 * number no save here waits for (the screen was made again, or a second save was asked while one was waited for and
 * the picker kept the first) runs no save, and the caller tells that nothing was saved. A save is run once, and only
 * with the folder picked for it: a picker closed without a folder leaves its save behind, never to run with a later one.
 */
internal class ManualSaveWaits {
    private var waiting: Pair<String, (SaveLocation?) -> Unit>? = null

    /** The number to open the picker with for [save]; it replaces any save waited for before. */
    fun ask(save: (SaveLocation?) -> Unit): String {
        val number = "manual-save:" + java.util.UUID.randomUUID()
        waiting = number to save
        return number
    }

    /** The save the folder came back for, once; null when none here waits for [number]. */
    fun take(number: String?): ((SaveLocation?) -> Unit)? {
        val asked = waiting ?: return null
        if (asked.first != number) return null
        waiting = null
        return asked.second
    }
}

/** Keep the requested operation with this picker, including when the same folder is reselected. */
@Composable
internal fun rememberManualSaveDestinationLauncher(
    location: SaveLocation?,
    /** Run inside the folder pick's own read (see [rememberDirectoryPickerLauncher]). */
    onSelected: suspend (SaveLocation) -> Unit,
    preferredFileManagerPackage: String? = null
): ((SaveLocation?) -> Unit) -> Unit {
    val context = LocalContext.current
    var selected by remember(location) { mutableStateOf(location) }
    val waits = remember { ManualSaveWaits() }
    val currentOnSelected by rememberUpdatedState(onSelected)
    val picker = rememberPurposeDirectoryPickerLauncher(
        onDirectorySelected = { picked, number ->
            selected = picked
            currentOnSelected(picked)
            val save = waits.take(number)
            if (save != null) save(picked)
            else android.widget.Toast.makeText(context, MANUAL_SAVE_NOT_DONE_NOTICE, android.widget.Toast.LENGTH_LONG).show()
        },
        use = { FolderUse.SETTING },
        preferredFileManagerPackage = preferredFileManagerPackage
    )
    return { action ->
        if (requiresVisibleManualSaveDestination(selected)) {
            picker(waits.ask(action))
        } else {
            action(selected)
        }
    }
}

internal fun requiresVisibleManualSaveDestination(location: SaveLocation?): Boolean =
    location == null || location is SaveLocation.Path && isDefaultManualSaveRoot(location.path)
