@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
package com.valoser.futacha

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Process
import com.valoser.futacha.shared.state.room.MigrationNumberFile
import com.valoser.futacha.shared.state.room.compat.BoardStoreChoice
import com.valoser.futacha.shared.state.room.compat.CompatDatabaseOpener
import com.valoser.futacha.shared.state.room.compat.CompatDatabases
import com.valoser.futacha.shared.state.room.compat.HistoryRouteChoice
import com.valoser.futacha.shared.state.room.compat.HistoryStoreChoice
import com.valoser.futacha.shared.state.room.compat.OwnPostChoice
import com.valoser.futacha.shared.state.room.compat.SavedThreadIndexChoice
import com.valoser.futacha.shared.state.room.compat.WatchAlertLedgerChoice
import com.valoser.futacha.shared.util.readTextWithin
import java.io.File
import java.io.FileOutputStream

/**
 * Debug-only (12-S5, design part 2 §6 "殺す試験の全部の止まる所（本物の元で）"): kills the app's own process at one
 * stop point of the real move, on whatever data the app has (an old version's data restored by tools/dev/seed/
 * kill-points.sh). A provider runs before Application.onCreate, so the hooks are in place before the move starts.
 *
 * The point is read from `noBackupFilesDir/`[FILE] (`opener.<CompatDatabaseOpener.Point>`, `history.<Point>`,
 * `saved.<Point>`, `ownpost.<Point>`, `ledger.<Point>`, `boards.<AppBoardsImporter.Point>` or
 * `compat_history.<HistoryRouteChoice.ImportPoint>`, and since Phase 14 3-4 `restore.<CompatDatabaseRestore.Point>`,
 * `backup.<CompatUserDataBackup.Point>`, `cleanup.<PreRoomCleanup.Point>`, `watch_result.<ClassicWatchResultRows.Point>`),
 * and `profile.<write>.<before|after>` for the mode switch's writes.
 * The file is deleted before the kill, so the next start runs
 * the move normally; [MARKER] says where it died. Without the file nothing is hooked. Never in a release build.
 */
class MigrationKillPointProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        val context = context?.applicationContext ?: return true
        val file = File(context.noBackupFilesDir, FILE)
        val wanted = runCatching { file.readTextWithin(KILL_POINT_FILE_MAX_BYTES).trim() }.getOrNull()?.takeIf(String::isNotEmpty) ?: return true
        val kill: (String) -> Unit = { reached ->
            if (reached == wanted) {
                file.delete()
                FileOutputStream(File(context.noBackupFilesDir, MARKER)).use {
                    it.write("killed-at=$reached pid=${Process.myPid()}".encodeToByteArray()); it.fd.sync()
                }
                Process.killProcess(Process.myPid())
                Thread.sleep(10_000) // never returns: the kill lands while the step is unfinished
            }
        }
        CompatDatabases.openerForTest = { ctx, name, forceHelper, onSetAside -> opener(ctx, name, forceHelper, onSetAside) { kill("opener.$it") } }
        HistoryStoreChoice.checkpointForTest = { kill("history.$it") }
        SavedThreadIndexChoice.checkpointForTest = { kill("saved.$it") }
        OwnPostChoice.checkpointForTest = { kill("ownpost.$it") }
        WatchAlertLedgerChoice.checkpointForTest = { kill("ledger.$it") }
        // Phase 13: the board import (12-S6) and としあき(仮)'s history import (12-S7 design 5's two points).
        BoardStoreChoice.checkpointForTest = { kill("boards.$it") }
        HistoryRouteChoice.checkpointForTest = { kill("compat_history.$it") }
        // Phase 14 3-4 (design 3-4's table): the restore, the start-up backup, the cleanup of the copies before Room and
        // the watch results' import.
        CompatDatabases.restoreCheckpointForTest = { kill("restore.$it") }
        CompatDatabases.backupCheckpointForTest = { kill("backup.$it") }
        CompatDatabases.preRoomCleanupCheckpointForTest = { kill("cleanup.$it") }
        CompatDatabases.watchResultImportCheckpointForTest = { kill("watch_result.$it") }
        // Each write of the mode switch (tools/dev/mode-switch-kill.sh), just before it and just after it.
        com.valoser.futacha.compat.experienceProfileWritePointForTest = { kill("profile.$it") }
        return true
    }

    /** CompatDatabases' own opener, with [checkpoint]. */
    private fun opener(
        context: Context,
        name: String,
        forceHelper: Boolean,
        onSetAside: (File) -> Unit,
        checkpoint: (CompatDatabaseOpener.Point) -> Unit,
    ): CompatDatabaseOpener {
        val user = name == CompatDatabases.DEFAULT_NAME
        return CompatDatabaseOpener(
            context = context,
            databaseName = name,
            numberFile = if (user) MigrationNumberFile(File(context.noBackupFilesDir, CompatDatabases.NUMBER_FILE_NAME)) else null,
            preRoomDirectory = File(context.noBackupFilesDir, CompatDatabases.PRE_ROOM_DIRECTORY),
            asideDirectory = File(context.noBackupFilesDir, CompatDatabases.ASIDE_DIRECTORY),
            forceHelperForTest = forceHelper,
            onSetAside = onSetAside,
            checkpoint = if (user) checkpoint else { _ -> },
            backupDirectory = if (user) CompatDatabases.backupDirectory(context) else null,
        )
    }

    /**
     * `content call --method restore`: what the stop screen's 「控えから戻す」 does, for tools/dev/seed/kill-points.sh
     * (its restore points): the candidate the stop screen would offer, restored. Only while the database is stopped.
     * Returns "restored", "no-candidate" or "failed: <message>" in the bundle's "result".
     */
    override fun call(method: String, arg: String?, extras: android.os.Bundle?): android.os.Bundle? {
        if (method != "restore") return null
        val context = context?.applicationContext ?: return null
        val result = runCatching {
            val source = CompatDatabases.restoreCandidate(context) ?: return@runCatching "no-candidate"
            CompatDatabases.restore(context, source)
            "restored"
        }.getOrElse { "failed: ${it.message}" }
        return android.os.Bundle().apply { putString("result", result) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        const val FILE = "migration-kill-at"
        const val MARKER = "migration-kill-marker"
    }
}

/** A kill point is a short name; a longer file is not one of ours. */
private const val KILL_POINT_FILE_MAX_BYTES = 256L
