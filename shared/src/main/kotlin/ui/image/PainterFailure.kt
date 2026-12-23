package com.valoser.futacha.shared.ui.image

import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest

/**
 * The failure of the request being shown, or null when this state is not an error or is the error of another request.
 *
 * A painter keeps its previous state for a moment after its request changes. An effect that steps through candidates
 * (the next URL, a retry, the original) runs again with the new request and still sees the old error. Read as the new
 * request's failure, that error skipped a candidate never tried: in eco mode a catalog thumbnail went straight from
 * /cat/ to the full-size original, and a saved history thumbnail was passed over.
 *
 * [shown] is what the painter was given: an [ImageRequest] (compared by its data and memory cache key, which a retry
 * changes) or the data itself. A restart of the very same request cannot be told apart from its earlier run; such
 * retries are bounded where they are made.
 *
 * Every read of a painter error's failure goes through here (`PainterFailureArchitectureTest`).
 */
fun AsyncImagePainter.State.failureOf(shown: Any?): Throwable? {
    val error = this as? AsyncImagePainter.State.Error ?: return null
    val ran = error.result.request
    val same = if (shown is ImageRequest) {
        ran.data == shown.data && ran.memoryCacheKey == shown.memoryCacheKey
    } else {
        ran.data == shown
    }
    return if (same) error.result.throwable else null
}
