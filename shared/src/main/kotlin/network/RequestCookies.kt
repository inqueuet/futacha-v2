package com.valoser.futacha.shared.network

import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * A cookie one request carries for itself, in place of the jar's cookie of the same name. It is sent only to [host]
 * (exactly that host) under [path], never stored, and never sent on a hop to another host or path (a redirect).
 *
 * A catalog GET carries its board's layout (cxyl) this way. The jar holds one layout per board, so two loads of a board
 * with different layouts had to run one at a time, under a lock held over the network, or a GET could carry the other
 * load's layout. With the layout on the request, neither waits for the other and neither sees the other's layout.
 */
class RequestCookie(name: String, value: String, host: String, path: String) {
    val name: String = name
    val value: String = value
    val host: String = host.lowercase()
    val path: String = path.ifBlank { "/" }

    init {
        require(isPersistentCookieNameAllowed(name)) { "A request cookie's name must be one the jar would send" }
        require(isPersistentCookieValueAllowed(value)) { "A request cookie's value must be one the jar would send" }
        require(this.host.isNotBlank()) { "A request cookie needs its host" }
    }

    /** Whether a hop to [hopHost] at [hopPath] gets this cookie: the same host, and the path or one under it. */
    fun appliesTo(hopHost: String, hopPath: String): Boolean {
        if (!hopHost.equals(host, ignoreCase = true)) return false
        val hop = hopPath.ifBlank { "/" }
        return hop == path || (path.endsWith('/') && hop.startsWith(path)) || hop.startsWith("$path/")
    }
}

private class RequestCookiesContext(val cookies: List<RequestCookie>) : CoroutineContext.Element {
    override val key: CoroutineContext.Key<RequestCookiesContext> = Key

    companion object Key : CoroutineContext.Key<RequestCookiesContext>
}

/** Runs [block] with its requests carrying [cookie] (see [RequestCookie]); a later cookie of the same name wins. */
suspend fun <T> withRequestCookie(cookie: RequestCookie, block: suspend () -> T): T {
    val earlier = coroutineContext[RequestCookiesContext]?.cookies.orEmpty().filterNot { it.name == cookie.name }
    return withContext(RequestCookiesContext(earlier + cookie)) { block() }
}

/** The cookies the calling coroutine's requests carry for themselves; the HTTP client passes them with the request. */
suspend fun currentRequestCookies(): List<RequestCookie> = coroutineContext[RequestCookiesContext]?.cookies.orEmpty()
