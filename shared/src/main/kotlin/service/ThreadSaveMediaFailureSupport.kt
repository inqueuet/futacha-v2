package com.valoser.futacha.shared.service

internal class ThreadSaveMediaDownloadFailure(
    message: String,
    val retryable: Boolean,
    cause: Throwable? = null,
    val httpStatus: Int? = null
) : Exception(message, cause)

/**
 * The place the file goes to did not take it (full, gone, refused), told apart from a file that could not be fetched:
 * the next file will most likely fail there too, however well it is fetched.
 */
internal class ThreadSaveMediaWriteFailure(cause: Throwable) : java.io.IOException("Could not write the media file: ${cause.message}", cause)

internal fun isThreadSaveMediaDownloadRetryable(error: Throwable?): Boolean {
    var current = error
    while (current != null) {
        if (current is ThreadSaveMediaDownloadFailure) {
            return current.retryable
        }
        current = current.cause
    }
    return true
}

internal fun isThreadSaveMediaHttpStatusRetryable(statusCode: Int): Boolean {
    return when (statusCode) {
        408, 425, 429 -> true
        in 400..499 -> false
        else -> true
    }
}
