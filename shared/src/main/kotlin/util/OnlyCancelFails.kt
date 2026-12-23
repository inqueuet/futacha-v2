package com.valoser.futacha.shared.util

/**
 * A suspend function whose only failure is a cancel: it changes memory under a lock (a `Mutex.withLock` around a map or a
 * counter) and nothing else. Run in `withContext(NonCancellable)` it always ends, so as a clean-up it needs no catch of
 * its own (Lint `UnguardedCleanup`). Lint checks the promise: a marked function throws nothing and suspends only in a
 * lock, in `withContext(NonCancellable)`, in a join, or in another marked function.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class OnlyCancelFails
