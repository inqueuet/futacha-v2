package com.valoser.futacha.shared.util

/**
 * Things made one after another and closed together: each is handed to [own] the moment it is made, with how it is
 * closed, so a failure while making a later one, while setting it up, or while closing an earlier one, cannot leave one
 * open.
 *
 * Why a part of its own: the video player took two pins, built the player inside a `try` that covered the build only,
 * and then made the audio holder and started it outside any `try`; a failure there left the player and both pins held
 * with nothing to close them, and on close a failing release of the audio holder skipped the player's own release.
 *
 * - [open] runs the making; if it fails, what was made so far is closed (latest first) and the failure goes on.
 * - [close] closes everything latest first, once; every close is tried even when one before it failed, and the first
 *   failure is thrown after all were tried (the others added to it as suppressed).
 * - Nothing can be owned after [close]: what a late step would make is closed at once and the step fails.
 *
 * Not thread-safe: made and closed on one thread (the main thread, for the player).
 */
class OwnedResources private constructor() : AutoCloseable {
    private val closes = ArrayList<() -> Unit>()
    private var closed = false

    /** [made], closed with [close] when these resources are. */
    fun <T> own(made: T, close: (T) -> Unit): T {
        if (closed) {
            close(made)
            error("owned after the resources were closed")
        }
        closes += { close(made) }
        return made
    }

    @Suppress("TooGenericExceptionCaught") // every close is tried; the first failure is thrown after all
    override fun close() {
        if (closed) return
        closed = true
        var first: Throwable? = null
        for (step in closes.asReversed()) {
            try {
                step()
            } catch (failure: Throwable) {
                if (first == null) first = failure else first.addSuppressed(failure)
            }
        }
        closes.clear()
        first?.let { throw it }
    }

    /** What [open] made, with the resources that close it. */
    class Opened<out T>(val value: T, val resources: OwnedResources)

    companion object {
        /** Runs [make]; on any failure in it, closes what it owned (latest first) and the failure goes on. */
        @Suppress("TooGenericExceptionCaught") // whatever ends the making closes what was made, then goes on
        inline fun <T> open(make: OwnedResources.() -> T): Opened<T> {
            val resources = create()
            try {
                return Opened(resources.make(), resources)
            } catch (failure: Throwable) {
                try {
                    resources.close()
                } catch (closing: Throwable) {
                    failure.addSuppressed(closing)
                }
                throw failure
            }
        }

        @PublishedApi
        internal fun create(): OwnedResources = OwnedResources()
    }
}

/**
 * Runs every one of [steps] in the order given, each even when one before it failed, and then throws the first failure
 * (the others added to it as suppressed). For the close of several things made apart (a service's player, session,
 * locks and focus; a model's sessions and tensors): written one after another, a step that threw left every later one
 * held.
 */
@Suppress("TooGenericExceptionCaught") // every step is tried; the first failure is thrown after all
fun closeEach(vararg steps: () -> Unit) {
    var first: Throwable? = null
    for (step in steps) {
        try {
            step()
        } catch (failure: Throwable) {
            if (first == null) first = failure else first.addSuppressed(failure)
        }
    }
    first?.let { throw it }
}

/**
 * Runs every one of [steps] after work that already ended, [ending] being how (null: it succeeded). The clean-up never
 * changes that ending: a failing step is added to [ending] as suppressed, and after a success it is only handed to
 * [lostAfterSuccess] (to be logged). Each step is tried even when one before it failed.
 *
 * Why a part of its own: an install closed its transport and removed its staging folder in `finally`; a close that threw
 * after the new data was published turned the install into a failure, and a removal that threw replaced a cancel or the
 * first failure, so the screen and the caller were told something other than what happened. Decide the ending first,
 * then clean up with this, then show and answer the ending.
 */
@Suppress("TooGenericExceptionCaught") // every step is tried; none changes the ending
fun cleanUpKeepingEnding(ending: Throwable?, lostAfterSuccess: (Throwable) -> Unit, vararg steps: () -> Unit) {
    for (step in steps) {
        try {
            step()
        } catch (failure: Throwable) {
            if (ending != null) { if (ending !== failure) ending.addSuppressed(failure) } else lostAfterSuccess(failure)
        }
    }
}
