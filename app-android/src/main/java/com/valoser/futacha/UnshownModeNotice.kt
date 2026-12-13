package com.valoser.futacha

import android.content.Context

/**
 * A mode switch that was saved but whose new screen could not be started from the Application (after the screen of
 * the old mode had closed): nothing is on screen to say so then, so it is kept here and said at the next start. The
 * saved mode and the thread link the switch kept are not touched.
 */
internal class UnshownModeNotice(
    private val read: () -> String?,
    private val write: (String?) -> Unit,
) {
    /** Starts the new mode's screen with [start]; a start the system refuses is kept for the next start of the app. */
    @Suppress("TooGenericExceptionCaught") // whatever the system throws, the switch stays saved and is told next time
    fun startOrKeep(start: () -> Unit): Boolean = try {
        start()
        true
    } catch (refused: RuntimeException) {
        write(refused::class.simpleName ?: "RuntimeException")
        com.valoser.futacha.shared.util.Logger.e("UnshownModeNotice", "The new mode's screen could not be started", refused)
        false
    }

    /**
     * The message to show, or null. It stays until [acknowledge] (once it was shown and closed): cleared when asked,
     * a screen that went before showing it lost it for good.
     */
    fun pending(): String? = if (read() == null) null else UNSHOWN_MODE_MESSAGE

    /** The message was shown and closed: it is not said again. */
    fun acknowledge() {
        if (read() != null) write(null)
    }

    companion object {
        private const val PREFS = "unshown_mode_notice"
        private const val KEY = "refused"

        fun of(context: Context): UnshownModeNotice {
            // Opened at the first read or write, not here: this is made on the main thread at the start, and opening
            // the settings file reads the disk. The reads run in the background (see MainActivity).
            val prefs by lazy { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
            return UnshownModeNotice(
                read = { prefs.getString(KEY, null) },
                // Written in the background (apply): this is called on the main thread, where a disk write could stall.
                write = { value -> prefs.edit().apply { if (value == null) remove(KEY) else putString(KEY, value) }.apply() },
            )
        }
    }
}

internal const val UNSHOWN_MODE_MESSAGE = "モードは切り替わりましたが、前回は新しいモードの画面を開けませんでした。"
