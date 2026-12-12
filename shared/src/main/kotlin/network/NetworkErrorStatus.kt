package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.NetworkException

/** The HTTP status of the first [NetworkException] in this error's cause chain, or null. */
internal fun Throwable.statusCodeOrNull(): Int? {
    var current: Throwable? = this
    while (current != null) {
        if (current is NetworkException) current.statusCode?.let { return it }
        current = current.cause
    }
    return null
}
