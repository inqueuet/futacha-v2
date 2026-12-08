package com.valoser.futacha

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.Process
import com.valoser.futacha.shared.state.room.MigrationNumberFile
import com.valoser.futacha.shared.state.room.MigrationRehearsal
import com.valoser.futacha.shared.state.room.compat.BoardImportRehearsal
import com.valoser.futacha.shared.state.room.compat.HistoryImportRehearsal
import java.io.File
import java.io.FileOutputStream
import kotlin.concurrent.thread

/**
 * Debug-only, separate process (12-S0, design 8-4): runs the migration's order on throwaway files under
 * noBackupFilesDir/[EXTRA_BASE] and kills its own Linux process at [EXTRA_POINT], so the instrumented test can start
 * the next run and check that nothing was lost. Touches no user database.
 */
class MigrationKillTestService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_BOARD_POINT)?.let { boardPoint -> return killBoardImport(intent, boardPoint, startId) }
        intent?.getStringExtra(EXTRA_HISTORY_POINT)?.let { historyPoint -> return killHistoryImport(intent, historyPoint, startId) }
        val base = intent?.getStringExtra(EXTRA_BASE)
        val point = intent?.getStringExtra(EXTRA_POINT)?.let { runCatching { MigrationRehearsal.Point.valueOf(it) }.getOrNull() }
        if (base.isNullOrBlank() || point == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        thread(name = "migration-kill-injector") {
            val dir = File(noBackupFilesDir, base)
            val marker = File(dir, MARKER)
            try {
                rehearsal(this, dir).run { reached ->
                    if (reached == point) {
                        write(marker, "killed-at=$reached pid=${Process.myPid()}")
                        Process.killProcess(Process.myPid())
                        Thread.sleep(10_000) // never returns: the kill lands while the step is unfinished
                    }
                }
                write(marker, "finished-without-reaching=$point")
            } catch (error: Throwable) {
                write(marker, "error=${error.javaClass.name}:${error.message}")
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** 12-S6 (design §5): the board import on throwaway files ([BoardImportRehearsal]), killed at [boardPoint]. */
    private fun killBoardImport(intent: Intent, boardPoint: String, startId: Int): Int {
        val base = intent.getStringExtra(EXTRA_BASE)
        val point = runCatching { BoardImportRehearsal.Point.valueOf(boardPoint) }.getOrNull()
        if (base.isNullOrBlank() || point == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        thread(name = "board-import-kill-injector") {
            val dir = File(noBackupFilesDir, base)
            val marker = File(dir, MARKER)
            try {
                kotlinx.coroutines.runBlocking {
                    BoardImportRehearsal(this@MigrationKillTestService, dir).run { reached ->
                        if (reached == point) {
                            write(marker, "killed-at=$reached pid=${Process.myPid()}")
                            Process.killProcess(Process.myPid())
                            Thread.sleep(10_000)
                        }
                    }
                }
                write(marker, "finished-without-reaching=$point")
            } catch (error: Throwable) {
                write(marker, "error=${error.javaClass.name}:${error.message}")
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    /** 12-S7 (design 5, 8-5): としあき(仮)'s history import on a throwaway database ([HistoryImportRehearsal]), killed at [historyPoint]. */
    private fun killHistoryImport(intent: Intent, historyPoint: String, startId: Int): Int {
        val base = intent.getStringExtra(EXTRA_BASE)
        val point = runCatching { HistoryImportRehearsal.Point.valueOf(historyPoint) }.getOrNull()
        if (base.isNullOrBlank() || point == null) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        thread(name = "history-import-kill-injector") {
            val dir = File(noBackupFilesDir, base).apply { mkdirs() }
            val marker = File(dir, MARKER)
            try {
                kotlinx.coroutines.runBlocking {
                    HistoryImportRehearsal(this@MigrationKillTestService, base).run { reached ->
                        if (reached == point) {
                            write(marker, "killed-at=$reached pid=${Process.myPid()}")
                            Process.killProcess(Process.myPid())
                            Thread.sleep(10_000)
                        }
                    }
                }
                write(marker, "finished-without-reaching=$point")
            } catch (error: Throwable) {
                write(marker, "error=${error.javaClass.name}:${error.message}")
            }
            stopSelf(startId)
        }
        return START_NOT_STICKY
    }

    private fun write(file: File, text: String) = FileOutputStream(file).use { it.write(text.encodeToByteArray()); it.fd.sync() }

    companion object {
        const val EXTRA_BASE = "base"
        const val EXTRA_POINT = "point"
        const val EXTRA_BOARD_POINT = "board_point"
        const val EXTRA_HISTORY_POINT = "history_point"
        const val MARKER = "kill-marker"

        /** The same files for the service and the test. */
        fun rehearsal(context: android.content.Context, dir: File) = MigrationRehearsal(
            context, File(dir, "legacy.db"), File(dir, "target.db"), MigrationNumberFile(File(dir, "number")),
            File(dir, "pre-room"), File(dir, "aside"),
        )
    }
}
