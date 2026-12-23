package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.url.URLBuilder
import com.valoser.futacha.shared.network.url.resolveUrlReference
import java.io.IOException

/** A request URL whose host other URL parsers would read differently; refused before sending. */
internal class AmbiguousRequestUrlException(message: String) : RequestNotSentException(message)

/**
 * An answered request sent on to an address that is refused. The first request went out and was answered, so a post told
 * this way may have been taken: never a [RequestNotSentException] (it was, and a post the server took was told as not
 * sent, and sent again).
 */
internal class RefusedRedirectException(message: String) : IOException(message)

/**
 * A request refused before any byte of it left the device (an ambiguous address, a header OkHttp cannot send): it is a
 * plain failure, never "the result is not known". A post refused so was told 「送信結果を確認できませんでした」.
 */
open class RequestNotSentException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * Whether an answered write (a post, an upload) was refused for certain: only a 4xx says so. A 5xx may come from a gateway
 * that passed it on, and a 3xx that was not followed often is what a board answers after taking it: neither yes nor no.
 */
internal fun isDefiniteWriteRefusal(status: Int): Boolean = status in 400..499

/**
 * Whether [value] can be sent as a request header value (OkHttp takes a tab and ' '..'~' only). A value taken from a
 * response and sent back (an ETag with obs-text, a control character) failed every later request built with it.
 */
internal fun isSendableHeaderValue(value: String): Boolean = value.all { it == '\t' || it in ' '..'~' }

/**
 * S4-1 defence in depth for URLs that were stored or passed along before they
 * were validated. Ktor ends the authority at `\`, so `https://evil.com\@may.2chan.net/b/res/1.htm`
 * is sent to evil.com with `\@may.2chan.net/b/res/1.htm` as its path, while a
 * string check reads it as a 2chan.net URL. Userinfo (`user@host`) hides the
 * host the same way. Neither is part of any URL this client is asked to load,
 * so such a request fails as a network error instead of reaching the host.
 */
internal fun isAmbiguousRequestUrl(url: URLBuilder): Boolean =
    url.encodedUser != null ||
        url.encodedPassword != null ||
        url.host.any(::isAmbiguousRequestHostChar) ||
        // Ktor 3.6 percent-encodes a literal backslash while parsing the path.
        // Inspect decoded segments so the transport-independent guard survives
        // that normalization, including an explicitly encoded backslash.
        url.pathSegments.any { '\\' in it }

/**
 * Phase 10-1: a redirect hop is refused when the URL it leads to, `location`
 * resolved against the URL that answered (`from`), is ambiguous in the sense of
 * [isAmbiguousRequestUrl] or names a non-ASCII host (a full-width dot or a
 * look-alike IDN; no Futaba or image host needs one). Pure so the OkHttp
 * transport (10-4) can use the same rule. An unparsable Location is refused.
 */
internal fun shouldRefuseRedirectHop(from: String, location: String): Boolean {
    val next = runCatching { resolveUrlReference(from, location) }.getOrElse { return true }
    return isAmbiguousRedirectTarget(next)
}

internal fun isAmbiguousRedirectTarget(url: URLBuilder): Boolean =
    isAmbiguousRequestUrl(url) || url.host.any { it.code > 0x7f }

// A host with `%`-escapes, whitespace or control characters is decoded or
// split differently by the engines (`evil.com%5C%40may.2chan.net`); no request
// host needs them.
private fun isAmbiguousRequestHostChar(char: Char): Boolean =
    char == '%' || char == '\\' || char == '@' || char.isWhitespace() || char.isISOControl()
