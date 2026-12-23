@file:MustUseReturnValues

package com.valoser.futacha.shared.ui.board

import android.content.Intent
import com.valoser.futacha.shared.model.SaveLocation
import com.valoser.futacha.shared.util.GrantHold
import com.valoser.futacha.shared.util.OutsideAppNotAnsweringException
import com.valoser.futacha.shared.util.OutsideAppSilentException
import com.valoser.futacha.shared.util.OutsideWait
import com.valoser.futacha.shared.util.outsideCall
import com.valoser.futacha.shared.util.GrantSystem
import com.valoser.futacha.shared.util.PersistedGrants

private const val FOLDER_PICK_RECORDS_MAX = 32

/**
 * The one queue of the folder picks that become settings, as long as the app, on the main thread (the record answers on
 * the screen, as it did when it ran in the pick's own read).
 */
internal val folderPickRecords by lazy {
    com.valoser.futacha.shared.util.WorkQueue("folder-pick-records", FOLDER_PICK_RECORDS_MAX, kotlinx.coroutines.Dispatchers.Main)
}

/**
 * [record] of a picked folder as a setting, on [lastingWork] in its turn on [queue]. Leaving the screen meanwhile never cuts
 * it (the folder is a setting the person asked for). [stillWanted] is asked again in the turn, right before the record: a
 * newer pick (or a mode left) asked before the turn came makes it record nothing, so an older folder never lands after a
 * newer one. The answer says whether it recorded; a failure (the queue full, the record's own) comes back failed.
 */
internal suspend fun recordFolderPickInTurn(
    lastingWork: com.valoser.futacha.shared.ui.LastingWork,
    queue: com.valoser.futacha.shared.util.WorkQueue,
    stillWanted: () -> Boolean,
    @com.valoser.futacha.shared.util.OutlivesTheScreen record: suspend () -> Unit,
): Result<Boolean> = lastingWork.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
    queue.run(com.valoser.futacha.shared.util.WorkQueue.CallerCancel.FreeAtOnce) {
        if (stillWanted()) {
            record()
            true
        } else false
    }
}.await()

/** How a picked folder ended: taken as the setting, or why not. */
internal sealed interface FolderPick {
    data class Accepted(val location: SaveLocation.TreeUri) : FolderPick

    /** A document, not a folder (the fallback of a file manager without the folder picker lets one be chosen). */
    data object NotAFolder : FolderPick

    /** The system's grant list did not read, or it refused to keep the grant. */
    data class GrantNotKept(val error: Throwable) : FolderPick

    data object CannotWrite : FolderPick

    /** The folder's app did not answer the write check in time, or too many of its calls are held. */
    data object NotAnswering : FolderPick

    /** A newer pick, a closed screen or another mode came first: nothing is said, and nothing was kept. */
    data object Dropped : FolderPick
}

/**
 * What a picked folder is for, decided by each picker with no default: it decides whether the folder must take a write
 * and whether its grant outlives the pick.
 */
enum class FolderUse {
    /** Kept as a setting: the folder must take a write, and its grant is kept before the setting is recorded. */
    SETTING,

    /**
     * Read now and not kept (an old app's backup): nothing is made or removed in the folder, so a folder that can only be
     * read (a write-protected card) works, and no grant is kept: the pick's own grant lasts while the app runs.
     */
    READ_ONCE,

    /** Written now and not kept (a backup saved once): it must take a write, and no grant is kept. */
    WRITE_ONCE,
}

internal const val FOLDER_GRANT_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

/** How long the write check of a picked folder may take, counted from its call. */
internal const val FOLDER_PROBE_WAIT_MILLIS = 10_000L

/** The answer of a picked folder's write check: null when the folder's app did not answer in time. */
internal typealias FolderProbe = suspend () -> Boolean?

/**
 * One acceptance for both pickers (the system's and a chosen file manager's). Only a tree is a folder. For a [FolderUse.SETTING]
 * its grant is had through [grants] (the list read and the take off the caller's thread, failures as answers), and kept
 * only once the folder could be written and the pick is still wanted; then [record] makes it the setting. Every other end
 * gives the grant back unless it was held before or another pick of the same folder has it in hand. A folder used once
 * never touches [grants]: the persisted grants are the same after the pick as before it, whatever the folder is used for
 * elsewhere. Only a [FolderUse.READ_ONCE] skips the write check (it makes and removes a probe file); [record] then does
 * what the pick was for.
 */
internal suspend fun acceptPickedFolder(
    uri: String,
    isTree: Boolean,
    use: FolderUse,
    grants: PersistedGrants,
    system: GrantSystem,
    probe: FolderProbe,
    stillWanted: () -> Boolean,
    record: suspend (SaveLocation) -> Unit,
): FolderPick {
    if (!isTree) return FolderPick.NotAFolder
    if (!stillWanted()) return FolderPick.Dropped
    when (use) {
        FolderUse.SETTING -> Unit
        FolderUse.READ_ONCE, FolderUse.WRITE_ONCE -> {
            if (use == FolderUse.WRITE_ONCE) when (probe()) {
                null -> return FolderPick.NotAnswering
                false -> return FolderPick.CannotWrite
                true -> Unit
            }
            if (!stillWanted()) return FolderPick.Dropped
            val location = SaveLocation.TreeUri(uri)
            record(location)
            return FolderPick.Accepted(location)
        }
    }
    val hold = grants.withGrant(system, uri, FOLDER_GRANT_FLAGS) { hand ->
        when (probe()) {
            null -> FolderPick.NotAnswering
            false -> FolderPick.CannotWrite
            true -> if (!stillWanted()) FolderPick.Dropped else {
                val location = SaveLocation.TreeUri(uri)
                // Kept before the setting is recorded: a record cut short by a newer pick may already have been written,
                // and a folder in the setting without its grant would stop working (a grant too many is the safe side).
                hand.keep()
                record(location)
                FolderPick.Accepted(location)
            }
        }
    }
    return when (hold) {
        is GrantHold.Ran -> hold.value
        is GrantHold.NotTaken -> FolderPick.GrantNotKept(hold.error)
    }
}

/**
 * Runs a folder's write [check] (make, write and remove a probe file) on a worker of the outside part ([outsideCall]) and
 * waits at most [waitMillis] from this call: null past it, or when too many calls to other apps are held. The caller is
 * free at the limit; the worker goes on until the folder's app answers, and the check removes its probe on every path, so
 * a probe the app makes late is still removed. A pick that gave up gives its persisted grant back at once; the grant for
 * now that came with the picker's answer lasts as long as the screen, so a late check can still remove its probe.
 */
internal suspend fun boundedFolderProbe(waitMillis: Long = FOLDER_PROBE_WAIT_MILLIS, check: () -> Boolean): Boolean? =
    outsideCall(OutsideWait.Within(waitMillis)) { check() }
        .fold({ it }, { error -> if (error is OutsideAppNotAnsweringException || error is OutsideAppSilentException) null else false })

/** What the person is told; null when nothing is said. */
internal fun folderPickMessage(pick: FolderPick): String? = when (pick) {
    is FolderPick.Accepted, FolderPick.Dropped -> null
    FolderPick.NotAFolder -> "選択した物はフォルダではありません。フォルダを選択してください。"
    is FolderPick.GrantNotKept -> "フォルダへのアクセス権限を保存できませんでした。別のフォルダを選択してください。"
    FolderPick.CannotWrite -> "選択したフォルダに書き込みできません。別のフォルダを選択してください。"
    FolderPick.NotAnswering -> "フォルダのアプリが応答しません。しばらく待ってから試してください。"
}
