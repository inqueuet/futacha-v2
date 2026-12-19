@file:MustUseReturnValues

package com.valoser.futacha.shared.util

import android.content.SharedPreferences

/**
 * The answer of a SharedPreferences write that must reach the disk. The only file that calls `Editor.commit()` (the Lint
 * check PreferencesCommitOutsideItsPart).
 *
 * Android's SharedPreferences puts the new values in its memory before it writes the file, and keeps them there when the
 * write fails: every read in this process then shows values the disk does not hold, and a kill brings the disk's back.
 * A watch read a snapshot back after a failed commit, found it, and told the phone it was saved; a mode switch read its
 * record back as gone and said the switch was undone. So:
 * - [Written]: on disk, and so is everything the memory held (a commit writes the whole file).
 * - [NotWritten]: not known to be on disk. **Reads of this file prove nothing** until a later commit is [Written]: they
 *   may show the new values. Never read back to decide it was saved; write again ([writeHeldValues]) or say not saved.
 */
sealed interface PreferencesCommit {
    data object Written : PreferencesCommit

    /** Refused or failed ([cause] when it threw). The memory may hold the new values; the disk holds the earlier ones. */
    data class NotWritten(val cause: Exception?) : PreferencesCommit
}

/** Makes [edits] and commits them, waiting for the disk (call it off the main thread). */
fun SharedPreferences.commitEdits(edits: SharedPreferences.Editor.() -> Unit): PreferencesCommit = try {
    val editor = edit()
    editor.edits()
    if (editor.commit()) PreferencesCommit.Written else PreferencesCommit.NotWritten(null)
} catch (@Suppress("TooGenericExceptionCaught") failure: Exception) { // whatever SharedPreferences threw
    PreferencesCommit.NotWritten(failure)
}

/**
 * Writes what the memory holds to the disk with no change of its own: after a [PreferencesCommit.NotWritten], the values
 * the memory kept reach the disk only through a later commit, and this is one. [PreferencesCommit.Written] means the
 * disk now holds what every read shows. (Android writes a commit with no change when the disk is behind the memory;
 * PreferencesCommitInstrumentedTest checks it on the real system, against the fake.)
 */
fun SharedPreferences.writeHeldValues(): PreferencesCommit = commitEdits { }
