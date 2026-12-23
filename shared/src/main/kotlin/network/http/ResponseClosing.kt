package com.valoser.futacha.shared.network.http

import okhttp3.Response

/**
 * Runs [block] on a response just taken, closing the response when the block fails (an exception or a cancel) before it
 * goes on; a block that returns hands the response on, open, as the caller decides. The response is given into this the
 * moment it is taken (ResponseClosingArchitectureTest): the hop interceptor saved the cookies between taking a response
 * and its try, and a save that failed left the response, and its connection, open.
 */
internal inline fun <T> Response.closingOnFailure(block: (Response) -> T): T = try {
    block(this)
} catch (@Suppress("TooGenericExceptionCaught") failure: Throwable) { // every failure closes it, then goes on as it was
    close()
    throw failure
}
