package com.valoser.futacha.wear

import android.util.Log

/**
 * The watch's only way to the log (a structural test fails `android.util.Log` anywhere else in the watch). Nothing that
 * came from the phone or the Data Layer reaches the log: a failure is logged as a fixed operation name and the kind of
 * the failure, never its message, causes or stack (a kotlinx.serialization error quotes the JSON it read, and a watch
 * alert holds board names, URLs and thread titles; a notification's privacy setting does not reach the log). There is
 * no form that takes a Throwable.
 */
internal object WearLog {
    fun w(tag: String, message: String) {
        Log.w(tag, message)
    }

    fun i(tag: String, message: String) {
        Log.i(tag, message)
    }

    /** Only when the tag's debug level is switched on (`adb shell setprop log.tag.<tag> DEBUG`). */
    fun d(tag: String, message: String) {
        if (Log.isLoggable(tag, Log.DEBUG)) Log.d(tag, message)
    }

    /** [operation] failed: its name and the kind of [failure], nothing the failure says. */
    fun failure(tag: String, operation: String, failure: Throwable?) {
        Log.w(tag, failureText(operation, failure))
    }

    fun failureText(operation: String, failure: Throwable?): String =
        "$operation failed (${failure?.let { it::class.simpleName } ?: "no reason given"})"
}
