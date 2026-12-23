package com.valoser.futacha.shared.util

/**
 * Work too heavy for the main thread, done synchronously: decoding or measuring a whole stored list, a file written or
 * deleted, a disk cache opened. A call of it runs only off the main thread, checked by Lint (`OffMainOnlyCall`):
 * inside a `withContext`, `runInterruptible`, `launch` or `async` given a dispatcher that is not the main one, inside
 * the operators of a flow that ends in `flowOn(...)` with such a dispatcher, or inside another function marked so.
 *
 * On a parameter of a function type it is the function's promise that it runs that block off the main thread (a
 * store's `locked` runs its block on its own writer): a call inside a block given there is off the main thread.
 *
 * A suspend function never carries the mark: it switches to a background dispatcher itself (main-safe), so its callers
 * need nothing. Before, heavy work was called from composables and screen scopes on the main thread (the watch results
 * decoded on every store write, a thread tree built, the history measured, picked files deleted, the video cache opened).
 */
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CONSTRUCTOR, AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.BINARY)
annotation class OffMainOnly
