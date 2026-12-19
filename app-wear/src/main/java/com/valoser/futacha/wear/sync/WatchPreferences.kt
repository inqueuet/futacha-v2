package com.valoser.futacha.wear.sync

import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The only way the watch opens a preferences file (AndroidApiPlacesArchitectureTest). Opening one reads its whole file
 * from the disk the first time, and every read waits for that: it never happens on the main thread, where the
 * complication, the tile and the first frame run (2026-12-15: the complication read the clock file there).
 *
 * [open] blocks and refuses the main thread (an [IllegalStateException]: a caller found there is a bug to fix, never a
 * read to allow); [read] is the suspending form for code that may be on it.
 */
internal object WatchPreferences {
    /** Tests: the files by name, in place of the app's (a fake that keeps memory and disk apart). */
    @Volatile internal var forTest: ((name: String) -> SharedPreferences)? = null

    fun open(context: Context, name: String): SharedPreferences {
        check(Looper.getMainLooper().thread !== Thread.currentThread()) { "the watch preferences $name opened on the main thread" }
        return forTest?.invoke(name) ?: context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    }

    /** [block] on the file [name], off the caller's thread. */
    suspend fun <T> read(context: Context, name: String, block: (SharedPreferences) -> T): T =
        withContext(Dispatchers.IO) { block(open(context, name)) }
}
