package com.valoser.futacha.shared.ui.board

import com.valoser.futacha.shared.ui.rememberNewestCall
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.ui.isDefaultManualSaveRoot

/** What is told when a folder comes back for a save that no longer waits for it: the folder is set, nothing was saved. */
internal const val MANUAL_SAVE_NOT_DONE_NOTICE = "保存先を設定しました。保存はまだしていません。もう一度保存してください。"

/**
 * The save that waits for a folder, under a number of its own that goes with the picker (saved with the wait, so it
 * outlives the screen being made again). A save is a function and cannot be saved: a folder that comes back with a
 * number no save here waits for (the screen was made again) runs no save, and the caller tells that nothing was saved.
 * A save is run once, and only with the folder picked for it: a picker closed without a folder leaves its save behind,
 * never to run with a later one. A second save asked while the picker of the first still waits is not taken (the picker
 * keeps the first one's number), and the first stays: it was replaced before the picker had answered, and neither ran.
 */
internal class ManualSaveWaits {
    private var waiting: Pair<String, (SaveLocation?) -> Unit>? = null

    /** Opens the picker for [save] with a number of its own; the save waits only when that opening started the picker. */
    fun ask(save: (SaveLocation?) -> Unit, open: (number: String) -> FolderPickerOpening) {
        val number = "manual-save:" + java.util.UUID.randomUUID()
        when (open(number)) {
            FolderPickerOpening.STARTED -> waiting = number to save
            FolderPickerOpening.ALREADY_WAITING, FolderPickerOpening.NOT_SHOWN -> Unit
        }
    }

    /** The save the folder came back for, once; null when none here waits for [number]. */
    fun take(number: String?): ((SaveLocation?) -> Unit)? {
        val asked = waiting ?: return null
        if (asked.first != number) return null
        waiting = null
        return asked.second
    }
}

/** Whether a picked folder became the setting. */
internal enum class SaveFolderRecord { RECORDED, NOT_RECORDED }

/**
 * Ends a pick of [picked]: records it, and runs the save that waits for [number] with it. A folder that was not recorded
 * serves that one save only; [use] hears of it only once it is the setting, so the next save asks again, as it would
 * after the screen is made again. [tellNothingSaved] when the folder is set and no save waits here; what was not
 * recorded is told by [record] itself.
 */
@com.valoser.futacha.shared.util.OutlivesTheScreen
internal suspend fun finishSaveFolderPick(
    waits: ManualSaveWaits, picked: SaveLocation, number: String?,
    @com.valoser.futacha.shared.util.OutlivesTheScreen record: suspend (SaveLocation) -> SaveFolderRecord,
    use: (SaveLocation) -> Unit,
    tellNothingSaved: () -> Unit,
) {
    val recorded = record(picked) == SaveFolderRecord.RECORDED
    if (recorded) use(picked)
    val save = waits.take(number)
    if (save != null) save(picked) else if (recorded) tellNothingSaved()
}

/** Keep the requested operation with this picker, including when the same folder is reselected. */
@Composable
internal fun rememberManualSaveDestinationLauncher(
    location: SaveLocation?,
    /**
     * Records the folder as the setting and answers whether it did; it tells the person itself when it did not. Run
     * inside the folder pick's own read, on the lasting work in its turn (see [rememberDirectoryPickerLauncher]).
     */
    @com.valoser.futacha.shared.util.OutlivesTheScreen onSelected: suspend (SaveLocation) -> SaveFolderRecord,
    preferredFileManagerPackage: String? = null
): ((SaveLocation?) -> Unit) -> Unit {
    val context = LocalContext.current
    var selected by remember(location) { mutableStateOf(location) }
    val waits = remember { ManualSaveWaits() }
    val currentOnSelected by rememberUpdatedState(onSelected)
    val picker = rememberPurposeDirectoryPickerLauncher(
        onDirectorySelected = { picked, number ->
            finishSaveFolderPick(waits, picked, number, record = { currentOnSelected(it) }, use = { selected = it }) {
                android.widget.Toast.makeText(context, MANUAL_SAVE_NOT_DONE_NOTICE, android.widget.Toast.LENGTH_LONG).show()
            }
        },
        use = { FolderUse.SETTING },
        preferredFileManagerPackage = preferredFileManagerPackage
    )
    return rememberNewestCall { action ->
        if (requiresVisibleManualSaveDestination(selected)) {
            waits.ask(action, picker)
        } else {
            action(selected)
        }
    }
}

internal fun requiresVisibleManualSaveDestination(location: SaveLocation?): Boolean =
    location == null || location is SaveLocation.Path && isDefaultManualSaveRoot(location.path)
