package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.web.HttpMethod

// A request whose retry loop the caller owns says so with RetryOwner.Caller (the port); the client then never retries
// it, so HttpBoardApi's retries are not multiplied by the client's.

internal fun isSafeAutomaticRetryMethod(method: HttpMethod): Boolean =
    method == HttpMethod.Get || method == HttpMethod.Head || method == HttpMethod.Options

internal fun shouldUseClientAutomaticRetry(
    method: HttpMethod,
    higherLayerRetryManaged: Boolean
): Boolean = isSafeAutomaticRetryMethod(method) && !higherLayerRetryManaged
