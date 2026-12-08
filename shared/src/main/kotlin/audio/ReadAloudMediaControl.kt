package com.valoser.futacha.shared.audio

/**
 * 9-4: what the read-aloud media session (notification, lock screen, Bluetooth, the watch's media controls) shows
 * and where its buttons go. The screen that reads aloud registers its own play / pause / stop / next / previous and
 * publishes where it is; the session only forwards. The latest registration is the one the buttons reach, as there
 * is a single session. The same "the screen registers, the outside calls" shape as ThreadReadAloudRemoteControl.
 *
 * Call from the main thread (registration, publish and the commands), like the session itself.
 */
object ReadAloudMediaControl {
    data class Handlers(
        val onPlay: () -> Unit,
        val onPause: () -> Unit,
        val onStop: () -> Unit,
        val onNext: () -> Unit,
        val onPrevious: () -> Unit
    )

    /**
     * [index] is 0-based; -1 (or [total] 0) means no position is known yet. [idle]: the screen has a thread open but
     * is not reading (audit 4); play starts it. An idle reader never keeps the notification or the paused hold, and a
     * reader that reads or is paused takes the buttons before any idle one.
     */
    data class State(
        val title: String,
        val boardName: String? = null,
        val isPlaying: Boolean = false,
        val index: Int = -1,
        val total: Int = 0,
        val idle: Boolean = false,
        /** The thread being read, for the launcher's "continue reading" shortcut (11-6, S-3); null leaves none. */
        val threadUrl: String? = null,
        /**
         * 12-8 (plan chapter 3, 7 A): the post being read, so the shortcut opens the thread at it. Only the ふたちゃ mode
         * sets it; the frozen modes leave it null and their shortcut opens the thread as before.
         */
        val postId: String? = null
    ) {
        /** "12／80" (1-based) once a position is known. */
        val positionText: String? get() = if (index >= 0 && total > 0) "${index + 1}／$total" else null
    }

    enum class Command { Play, Pause, Stop, Next, Previous }

    class Registration internal constructor(internal val handlers: Handlers, state: State) {
        @Volatile internal var state: State = state
            private set

        fun publish(state: State) {
            val wasCurrent = synchronized(entries) { selected() === this }
            this.state = state
            if (wasCurrent || synchronized(entries) { selected() === this }) notifyListeners()
        }

        fun unregister() {
            val wasCurrent = synchronized(entries) {
                val current = selected() === this
                entries.remove(this)
                current
            }
            if (wasCurrent) notifyListeners()
        }
    }

    private val entries = mutableListOf<Registration>()
    private val listeners = mutableListOf<() -> Unit>()

    /** The latest reader that reads or is paused, else the latest idle one. Hold the [entries] lock. */
    private fun selected(): Registration? = entries.lastOrNull { !it.state.idle } ?: entries.lastOrNull()

    fun register(state: State, handlers: Handlers): Registration {
        val registration = Registration(handlers, state)
        synchronized(entries) { entries += registration }
        notifyListeners()
        return registration
    }

    /** The state the buttons act on, or null when no reader is registered. */
    fun current(): State? = synchronized(entries) { selected() }?.state

    /** Sends [command] to the latest registration. Returns false when none is registered. */
    fun dispatch(command: Command): Boolean {
        val handlers = synchronized(entries) { selected() }?.handlers ?: return false
        when (command) {
            Command.Play -> handlers.onPlay()
            Command.Pause -> handlers.onPause()
            Command.Stop -> handlers.onStop()
            Command.Next -> handlers.onNext()
            Command.Previous -> handlers.onPrevious()
        }
        return true
    }

    /** Called after any change of the current registration or its state. Returns a function that removes it. */
    fun addListener(listener: () -> Unit): () -> Unit {
        synchronized(listeners) { listeners += listener }
        return { synchronized(listeners) { listeners -= listener } }
    }

    private fun notifyListeners() {
        synchronized(listeners) { listeners.toList() }.forEach { it() }
    }

    internal fun resetForTest() {
        synchronized(entries) { entries.clear() }
        synchronized(listeners) { listeners.clear() }
    }
}
