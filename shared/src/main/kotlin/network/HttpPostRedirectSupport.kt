package com.valoser.futacha.shared.network

/**
 * Requests sent for one call, redirect hops and automatic read retries included. Same as OkHttp's 20 redirects; a
 * loop fails with [com.valoser.futacha.shared.network.http.TooManySendsException] ([com.valoser.futacha.shared.network.http.FutabaHopInterceptor]).
 */
internal const val MAX_SENDS_PER_CALL = 20

/**
 * Automatic retries of the Futaba and image clients; reads only, see [shouldUseClientAutomaticRetry]. Futaba's legacy
 * HTTP servers occasionally close a keep-alive socket before the next response headers arrive, so idempotent reads
 * are retried and catalog/thread/media loads recover without ever replaying a reply, thread creation or deletion POST.
 */
internal const val CLIENT_AUTOMATIC_MAX_RETRIES = 2
