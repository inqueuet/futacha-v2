package com.valoser.futacha.shared.network

// A request whose retry loop the caller owns says so with RetryOwner.Caller (the port); the client then never retries
// it, so HttpBoardApi's retries are not multiplied by the client's.

internal fun isSafeAutomaticRetryMethod(method: String): Boolean =
    method == "GET" || method == "HEAD" || method == "OPTIONS"

internal fun shouldUseClientAutomaticRetry(
    method: String,
    higherLayerRetryManaged: Boolean
): Boolean = isSafeAutomaticRetryMethod(method) && !higherLayerRetryManaged
