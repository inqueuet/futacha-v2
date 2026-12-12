@file:MustUseReturnValues

package com.valoser.futacha.shared.util


import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File

/** What a hard link attempt gave. */
internal enum class LinkOutcome { LINKED, TARGET_EXISTS, UNSUPPORTED }

/** The file operations [renameFileIfAbsent] needs (android.system.Os in the app, java.nio in tests). */
internal interface RenameIfAbsentOps {
    /** Hard-links [to] to [from]; fails with [LinkOutcome.TARGET_EXISTS] when [to] is there, atomically. */
    fun link(from: String, to: String): LinkOutcome
    /** Removes one name; false if it could not. */
    fun remove(path: String): Boolean
    fun exists(path: String): Boolean
    /** Both names are the same file (one inode), as a link left by an earlier, cut-off call. */
    fun sameFile(a: String, b: String): Boolean
    /** The rename used where hard links are not supported (shared storage over FUSE, FAT). */
    fun renameReplacing(from: String, to: String): Boolean
}

/**
 * Renames [from] to [to] only if no file is at [to] (Phase 14 stage 4, 11-S9: a hard link then the removal of the
 * old name, in place of "check, then rename", which replaced a file created at [to] in between). True when the file
 * is now at [to] alone; false when nothing changed.
 *
 * - [to] already there: false, unless it is the same file as [from] (a link left by a cut-off call): then the old
 *   name goes and the rename counts as done.
 * - Hard links not supported: the earlier check-then-rename, so such folders work as before.
 * - The old name cannot be removed after the link: the new link is removed again (nothing changed). If even that
 *   fails, both names stay on the one file and the call counts as done: the file is complete under [to].
 */
internal fun renameFileIfAbsent(from: String, to: String, ops: RenameIfAbsentOps): Boolean {
    when (ops.link(from, to)) {
        LinkOutcome.TARGET_EXISTS -> {
            if (!ops.sameFile(from, to)) return false
            // Not removed: both names stay on the one file, which is complete under [to] (see above).
            val _ = ops.remove(from)
            return true
        }
        LinkOutcome.UNSUPPORTED -> return !ops.exists(to) && ops.renameReplacing(from, to)
        LinkOutcome.LINKED -> Unit
    }
    if (ops.remove(from)) return true
    return !ops.remove(to)
}

/** [RenameIfAbsentOps] over android.system.Os (link(2), remove(3), stat(2)). */
internal object AndroidRenameIfAbsentOps : RenameIfAbsentOps {
    override fun link(from: String, to: String): LinkOutcome = try {
        Os.link(from, to)
        LinkOutcome.LINKED
    } catch (e: ErrnoException) {
        if (e.errno == OsConstants.EEXIST) LinkOutcome.TARGET_EXISTS else LinkOutcome.UNSUPPORTED
    }

    override fun remove(path: String): Boolean = try {
        Os.remove(path)
        true
    } catch (_: ErrnoException) {
        false
    }

    override fun exists(path: String): Boolean = File(path).exists()

    override fun sameFile(a: String, b: String): Boolean = try {
        val first = Os.stat(a)
        val second = Os.stat(b)
        first.st_dev == second.st_dev && first.st_ino == second.st_ino
    } catch (_: ErrnoException) {
        false
    }

    override fun renameReplacing(from: String, to: String): Boolean = File(from).renameTo(File(to))
}
