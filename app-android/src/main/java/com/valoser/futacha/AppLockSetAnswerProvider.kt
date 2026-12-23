package com.valoser.futacha

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.valoser.futacha.shared.service.TitlesOutsideTheApp

/**
 * Tells the app's other processes whether the app lock is set, from the main process, the only one that opens the
 * settings (a DataStore opened from two processes can lose writes). Not exported: only this app's processes ask.
 * The answer is "set" until the main process has read the setting, so an early question gets the safe side.
 */
class AppLockSetAnswerProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != METHOD) return null
        // Read on the asking binder thread: a value already in memory, no disk.
        return Bundle().apply { putBoolean(KEY_SET_OR_UNKNOWN, TitlesOutsideTheApp.hidden.value) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        internal const val METHOD = "lockSetOrUnknown"
        internal const val KEY_SET_OR_UNKNOWN = "setOrUnknown"

        fun authority(context: Context): String = "${context.packageName}.applockset"

        /**
         * Asks the main process (starting it when it is not running), on a worker of its own: the asker is never held
         * by a slow start (outsideCall). True when the lock is set, not yet known, or the question could not be
         * answered: whoever asks protects then.
         */
        suspend fun lockSetOrUnknown(context: Context): Boolean =
            com.valoser.futacha.shared.util.outsideCall(com.valoser.futacha.shared.util.OUTSIDE_QUESTION_WAIT) {
                kotlinx.coroutines.runInterruptible {
                    context.contentResolver.call(Uri.parse("content://${authority(context)}"), METHOD, null, null)
                        ?.takeIf { it.containsKey(KEY_SET_OR_UNKNOWN) }
                        ?.getBoolean(KEY_SET_OR_UNKNOWN)
                }
            }.getOrNull() ?: true
    }
}
