package com.valoser.futacha.shared.web

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.valoser.futacha.shared.util.CountedPlaces
import java.lang.ref.WeakReference

/**
 * Every WebView of the app is made here (a structural test fails `WebView(` anywhere else), so every page stops while
 * the app lock is up: JavaScript, its timers, parsing and layout, in every WebView at once ([WebView.pauseTimers] is
 * process-wide; the owner chose this for the lock, 2026-12-14). [WebView.onPause] alone, which each screen still calls,
 * stops media and plug-ins but not the script, so a page went on running and loading under the lock.
 *
 * - **What the lock is**: [setAppLocked], from [com.valoser.futacha.shared.ui.FutachaAppLockHolder] on each change of
 *   its unlocked state, synchronously (Android pauses recomposition while the activity is stopped, so a value from
 *   composition would come too late).
 * - **What keeps pages running under the lock**: a [Hold] — a window not under the lock in front (the saved HTML
 *   viewer, which shows an exported file without the lock screen and stops the main activity, which locks the app),
 *   or a posting step that runs the board's own script without showing a page (a send pressed just before the lock
 *   otherwise timed out unsent). Holds are counted with [CountedPlaces]; past [MAX_HOLDS] none is given and the pages
 *   stay stopped.
 * - **A WebView made while stopped** starts stopped: the state is put on each new view.
 * - **Destroying**: only [destroy] destroys a WebView (a structural test fails `.destroy()` elsewhere). It takes the view
 *   off the list first and records it, so nothing is sent to a destroyed view: the posting step's view was destroyed and
 *   then, still on the list (a weak reference lives until it is collected), took the next pause, which a destroyed view
 *   does not carry out, and the pages went on under the lock.
 * - **Thread**: WebView calls need the main thread; a change from elsewhere is posted to it.
 */
object FutachaWebViews {
    /** The process-wide timer switch of the WebView: Android's, or a test's. */
    interface Timers {
        fun pause(view: WebView)
        fun resume(view: WebView)
    }

    private object AndroidTimers : Timers {
        override fun pause(view: WebView) = view.pauseTimers()
        override fun resume(view: WebView) = view.resumeTimers()
    }

    /** A reason the pages run under the lock; [release] gives it back once, however many times it is called. */
    class Hold internal constructor(private val place: CountedPlaces.Place) {
        fun release() {
            if (place.giveBack()) onMain(::apply)
        }
    }

    const val MAX_HOLDS = 16

    private val holds = CountedPlaces(MAX_HOLDS)
    @Volatile private var locked = false
    @Volatile private var timers: Timers = AndroidTimers
    /** The views made and not destroyed, any of which switches the process-wide timers; main thread only. */
    private val views = mutableListOf<WeakReference<WebView>>()
    /** Views destroyed by [destroy]: never registered again, never sent anything. */
    private val destroyed = java.util.Collections.newSetFromMap(java.util.WeakHashMap<WebView, Boolean>())
    /** What was last put on the timers; null before any view. */
    @Volatile private var applied: Boolean? = null

    /**
     * Makes a WebView of the app, stopped when the pages are stopped now; null on a device that cannot make one now (its
     * WebView package is missing, off or being replaced): the caller says so in its place. The constructor throws there,
     * and only one of the screens caught it: the others ended the app. Main thread.
     */
    fun createOrNull(context: Context): WebView? =
        try {
            create(context)
        } catch (@Suppress("TooGenericExceptionCaught") missing: Exception) { // what Android throws here has no public type
            com.valoser.futacha.shared.util.Logger.e("FutachaWebViews", "This device cannot make a WebView now", missing)
            null
        }

    /** As [createOrNull], for work whose failure is told as its own ([withWebView]). */
    @PublishedApi internal fun create(context: Context): WebView = WebView(context).also(::register)

    /**
     * [view] in a frame that keeps it clear of the system bars and cutouts, for a window whose whole content is a page.
     * The room is the frame's: the WebView of Android 8 ignores padding of its own, and a page's first line lay under
     * the clock (a structural test keeps window insets off WebViews). [background] fills the room.
     */
    fun insideSystemBars(view: WebView, background: Int): ViewGroup = FrameLayout(view.context).apply {
        setBackgroundColor(background)
        addView(view, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        ViewCompat.setOnApplyWindowInsetsListener(this) { frame, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            frame.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    /** Whether the app lock is up (the app content is not shown). */
    fun setAppLocked(value: Boolean) {
        if (locked == value) return
        locked = value
        onMain(::apply)
    }

    /**
     * Keeps the pages running under the lock until [Hold.release]; null when [MAX_HOLDS] are held already. Only through
     * [withPagesRunning] and [keepPagesRunningWhileResumed] outside this file (a structural test), so a hold is always
     * given back: the posting step took one and then made its view outside the `try`, so a failure there kept the pages
     * running under every later lock.
     */
    internal fun hold(): Hold? = holds.tryTake()?.let(::Hold).also { onMain(::apply) }

    /**
     * Runs [block] with the pages running under the lock, and gives the hold back once however [block] ends (an answer,
     * a failure or a cancel). Past [MAX_HOLDS] the block runs without one. Main thread.
     */
    inline fun <T> withPagesRunning(block: () -> T): T {
        val running = holdForScope()
        try {
            return block()
        } finally {
            running?.release()
        }
    }

    @PublishedApi internal fun holdForScope(): Hold? = hold()

    /**
     * Makes a WebView for [block] and destroys it through [destroy] however [block] ends; a failing `stopLoading()` does
     * not keep it from being destroyed. Main thread.
     */
    inline fun <T> withWebView(context: Context, block: (WebView) -> T): T = withWebViewMadeBy({ create(context) }, block)

    @PublishedApi internal inline fun <T> withWebViewMadeBy(make: () -> WebView, block: (WebView) -> T): T {
        val view = make()
        try {
            return block(view)
        } finally {
            try {
                view.stopLoading()
            } finally {
                destroy(view)
            }
        }
    }

    /**
     * Keeps the pages running while [owner] is resumed (a window not under the lock, in front), and gives the hold back
     * at its pause and its destroy. Main thread.
     */
    fun keepPagesRunningWhileResumed(owner: androidx.lifecycle.LifecycleOwner) {
        owner.lifecycle.addObserver(object : androidx.lifecycle.DefaultLifecycleObserver {
            private var running: Hold? = null
            override fun onResume(owner: androidx.lifecycle.LifecycleOwner) {
                if (running == null) running = hold()
            }
            override fun onPause(owner: androidx.lifecycle.LifecycleOwner) = giveBack()
            override fun onDestroy(owner: androidx.lifecycle.LifecycleOwner) {
                giveBack()
                owner.lifecycle.removeObserver(this)
            }
            private fun giveBack() {
                running?.release()
                running = null
            }
        })
    }

    /** Whether the pages are stopped now. */
    val paused: Boolean get() = locked && holds.inUse() == 0

    /**
     * Destroys [view]: off the list first, so no later pause or resume goes to it, then [WebView.destroy]. A second call
     * does nothing. Main thread.
     */
    fun destroy(view: WebView) {
        if (!destroyed.add(view)) return
        views.removeAll { it.get().let { alive -> alive == null || alive === view } }
        view.destroy()
    }

    /** Whether [view] was destroyed through [destroy]. */
    fun isDestroyed(view: WebView): Boolean = view in destroyed

    internal fun register(view: WebView) {
        check(view !in destroyed) { "a destroyed WebView is not registered" }
        views.removeAll { it.get() == null }
        views += WeakReference(view)
        // A new view takes the current state even when it is the one already applied: the timers' state of a process
        // whose last view went is not something to rely on.
        put(view, paused)
    }

    private fun apply() {
        val pause = paused
        if (applied == pause) return
        views.removeAll { it.get() == null }
        val view = views.lastOrNull()?.get() ?: return
        put(view, pause)
    }

    private fun put(view: WebView, pause: Boolean) {
        if (pause) timers.pause(view) else timers.resume(view)
        applied = pause
    }

    private fun onMain(block: () -> Unit) {
        val main = Looper.getMainLooper()
        if (main == null || Looper.myLooper() == main) block() else Handler(main).post(block)
    }

    /** For tests: the timer switch and a clean state. */
    internal fun resetForTest(testTimers: Timers) {
        timers = testTimers
        locked = false
        views.clear()
        destroyed.clear()
        applied = null
    }
}
