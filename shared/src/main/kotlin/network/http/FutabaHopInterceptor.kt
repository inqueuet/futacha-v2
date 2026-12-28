package com.valoser.futacha.shared.network.http

import com.valoser.futacha.shared.network.AmbiguousRequestUrlException
import com.valoser.futacha.shared.network.RefusedRedirectException
import com.valoser.futacha.shared.network.CLIENT_AUTOMATIC_MAX_RETRIES
import com.valoser.futacha.shared.network.FUTABA_BROWSER_ACCEPT_LANGUAGE
import com.valoser.futacha.shared.network.FutabaBrowserIdentity
import com.valoser.futacha.shared.network.MAX_SENDS_PER_CALL
import com.valoser.futacha.shared.network.REQUEST_TIMEOUT_MS
import com.valoser.futacha.shared.network.isAmbiguousRedirectTarget
import com.valoser.futacha.shared.network.isFutabaHost
import com.valoser.futacha.shared.network.isPersistentCookieNameAllowed
import com.valoser.futacha.shared.network.isPersistentCookieValueAllowed
import com.valoser.futacha.shared.network.shouldRefuseRedirectHop
import com.valoser.futacha.shared.network.url.URLBuilder
import com.valoser.futacha.shared.network.url.resolveUrlReference
import com.valoser.futacha.shared.network.url.Url
import com.valoser.futacha.shared.site.FUTABOARD_HOST
import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.pow
import kotlin.random.Random

/** The cookie transaction a request belongs to, as an OkHttp request tag (10-4). */
class CookieTransactionTag(val id: Long)

/** The cookies a request carries for itself ([com.valoser.futacha.shared.network.RequestCookie]), as an OkHttp request tag. */
class RequestCookiesTag(val cookies: List<com.valoser.futacha.shared.network.RequestCookie>)

/** Per-request overrides the hop interceptor reads from the request (tags, or headers from the Ktor facade). */
class HopRequestOptions(
    val callerRetries: Boolean = false,
    val hopTimeoutMillis: Long? = null,
    /**
     * The caller waits out the pause before an automatic retry itself (a coroutine, audit 27): the interceptor then
     * fails the call with [HopRetryPendingException] instead of sleeping on an OkHttp thread, and the caller sends
     * [HopRetryPendingException.resumed] after the wait.
     */
    val retryWaitsInCaller: Boolean = false,
)

/** Where a call resumed after a retry wait picks up: the attempt, the sends so far and whether a redirect was followed. */
class HopResume(val attempt: Int, val sends: Int, val redirected: Boolean)

/**
 * An automatic retry is due after [delayMillis]; thrown only for [HopRequestOptions.retryWaitsInCaller]. [resumed] is
 * the hop to send after the wait, carrying its [HopResume], so the retry limit and the send limit stay those of one call.
 */
class HopRetryPendingException(
    val delayMillis: Long,
    private val hop: Request,
    private val resume: HopResume,
    cause: Throwable?,
) : IOException("Automatic retry pending", cause) {
    val resumed: Request get() = hop.newBuilder().tag(HopResume::class.java, resume).build()
}

/**
 * Response header the interceptor adds when it followed a redirect: the URL of the last hop (the port's
 * `HttpResponseView.finalUrl` reads it).
 */
const val HOP_FINAL_URL_HEADER = "X-Futacha-Final-Url"

/** The call sent more requests (hops and retries together) than [MAX_SENDS_PER_CALL]; as Ktor's SendCountExceedException was. */
class TooManySendsException(limit: Int) : IOException("Max send count $limit exceeded")

/** One hop took longer than its request timeout (Ktor's HttpRequestTimeoutException, per hop). */
class HopTimeoutException(url: String, millis: Long) : InterruptedIOException("Request timeout has expired [url=$url, request_timeout=$millis ms]")

/** A redirect hop of an image request led to a URL the image policy refuses (Ktor: ImageRequestRejected). */
class ImageRedirectRejectedException : IOException("Not an image transport request")

/**
 * The Futaba client's whole per-hop policy as one OkHttp application interceptor (Phase 10 design 10-4), replacing
 * the Ktor plugins of `configureFutabaClient` / `configureAndroidImageClient`: every hop is checked (10-1), carries
 * the browser identity on Futaba hosts only, gets its cookies from the [CookieStore] and stores its Set-Cookie
 * headers (in the request's cookie transaction), redirects are followed here (POST 301/302/303 as a body-less GET,
 * POST 307/308 returned, https to http returned), reads are retried (GET/HEAD/OPTIONS, 5xx and failures, twice),
 * and a call sends at most [MAX_SENDS_PER_CALL] requests. OkHttp itself must not follow redirects.
 */
class FutabaHopInterceptor(
    private val cookies: CookieStore?,
    private val images: Boolean = false,
    private val defaultHopTimeoutMillis: Long = if (images) IMAGE_REQUEST_TIMEOUT_MS else REQUEST_TIMEOUT_MS,
    private val retryDelayMillis: (attempt: Int) -> Long = ::exponentialRetryDelayMillis,
    private val userAgent: () -> String? = FutabaBrowserIdentity::userAgentBlocking,
) : Interceptor {
    /**
     * SEC-01: anything but an IOException thrown here is rethrown by OkHttp on its dispatcher thread for an enqueued
     * call, which kills the process. Runtime failures (a URL or header OkHttp or the URL parser refuses) fail the call
     * as an IOException instead; a cancellation stays a cancellation, as an [InterruptedIOException].
     */
    override fun intercept(chain: Interceptor.Chain): Response = try {
        interceptHops(chain)
    } catch (e: IOException) {
        throw e
    } catch (e: CancellationException) {
        throw InterruptedIOException("Canceled").apply { initCause(e) }
    } catch (e: RuntimeException) {
        throw IOException("Request failed: ${e.javaClass.simpleName}", e)
    }

    private fun interceptHops(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val transaction = original.tag(CookieTransactionTag::class.java)?.id
        val options = original.tag(HopRequestOptions::class.java)
        val callerRetries = options?.callerRetries == true
        val hopTimeout = options?.hopTimeoutMillis ?: defaultHopTimeoutMillis
        val resume = original.tag(HopResume::class.java)
        var request = original
        val sends = SendCounter().apply { count = resume?.sends ?: 0 }
        var redirected = resume?.redirected ?: false
        var firstAttempt = resume?.attempt ?: 0
        while (true) {
            checkHop(request, redirected)
            val hop = request
            val wasRedirected = redirected
            val response = sendWithRetry(chain, prepare(request, transaction), callerRetries, hopTimeout, sends, firstAttempt) { attempt, cause ->
                val millis = retryDelayMillis(attempt)
                if (options?.retryWaitsInCaller == true && millis > 0L) {
                    throw HopRetryPendingException(millis, hop, HopResume(attempt, sends.count, wasRedirected), cause)
                }
                pause(chain, millis)
            }
            val next = response.closingOnFailure {
                firstAttempt = 0
                // Inside: a cookie save that fails (or is interrupted) closes the response it read them from.
                storeCookies(response, transaction)
                nextHop(request, response)
            } ?: return if (!redirected) response else
                response.newBuilder().header(HOP_FINAL_URL_HEADER, response.request.url.toString()).build()
            response.close()
            redirected = true
            request = next
        }
    }

    private class SendCounter { var count = 0 }

    private fun checkHop(request: Request, redirected: Boolean) {
        val url = request.url.toString()
        if (isAmbiguousRedirectTarget(URLBuilder(url))) {
            throw if (redirected) RefusedRedirectException("Refused an ambiguous redirect hop URL")
            else AmbiguousRequestUrlException("Refused an ambiguous request URL")
        }
        if (images && !isAllowedImageRequest(request.method, request.url)) {
            throw ImageRedirectRejectedException()
        }
    }

    /** The hop as sent: the caller's request plus this hop's identity and cookies (never carried to the next hop). */
    private fun prepare(request: Request, transaction: Long?): Request {
        val builder = request.newBuilder().removeHeader("Cookie")
        // ふたボード too: its check of the person is passed in the WebView, and its writes are then sent as that browser.
        if (isFutabaHost(request.url.host) || request.url.host == FUTABOARD_HOST) {
            userAgent()?.let { agent ->
                builder.header("User-Agent", agent)
                if (request.header("Accept-Language") == null) builder.header("Accept-Language", FUTABA_BROWSER_ACCEPT_LANGUAGE)
            }
        }
        // The request's own cookies, for this hop's host and path only, in place of the jar's of the same name.
        val own = request.tag(RequestCookiesTag::class.java)?.cookies.orEmpty()
            .filter { it.appliesTo(request.url.host, request.url.encodedPath) }
        val store = cookies
        val fromJar = if (store != null) {
            val url = request.url.toString()
            // SEC-01: OkHttp refuses a header value with control or non-ASCII characters; a cookie stored before the
            // jar checked for them is skipped rather than failing every request to its host.
            runBlocking { store.cookiesFor(url, transaction) }
                .filter { isPersistentCookieNameAllowed(it.name) && isPersistentCookieValueAllowed(it.value) }
                .filter { stored -> own.none { it.name == stored.name } }
                .map { it.name to it.value }
        } else {
            emptyList()
        }
        val sent = fromJar + own.map { it.name to it.value }
        if (sent.isNotEmpty()) builder.header("Cookie", sent.joinToString("; ") { (name, value) -> "$name=$value" })
        return builder.build()
    }

    private fun storeCookies(response: Response, transaction: Long?) {
        val store = cookies ?: return
        val headers = response.headers("Set-Cookie")
        if (headers.isEmpty()) return
        val url = response.request.url.toString()
        runBlocking { store.save(url, headers, transaction) }
    }

    private fun sendWithRetry(
        chain: Interceptor.Chain,
        request: Request,
        callerRetries: Boolean,
        hopTimeout: Long,
        sends: SendCounter,
        firstAttempt: Int,
        waitBeforeRetry: (attempt: Int, cause: IOException?) -> Unit,
    ): Response {
        val retries = !images && !callerRetries && request.method in AUTOMATIC_RETRY_METHODS
        var attempt = firstAttempt
        while (true) {
            if (++sends.count > MAX_SENDS_PER_CALL) throw TooManySendsException(MAX_SENDS_PER_CALL)
            val response = try {
                proceedWithin(chain, request, hopTimeout)
            } catch (e: IOException) {
                if (!retries || attempt >= CLIENT_AUTOMATIC_MAX_RETRIES || chain.call().isCanceled() ||
                    e is AmbiguousRequestUrlException
                ) throw e
                attempt++
                waitBeforeRetry(attempt, e)
                continue
            }
            if (retries && response.code in 500..599 && attempt < CLIENT_AUTOMATIC_MAX_RETRIES) {
                response.close()
                attempt++
                waitBeforeRetry(attempt, null)
                continue
            }
            return response
        }
    }

    /** One hop, failed after [millis] until its headers arrive (Ktor's request timeout counted per hop). */
    private fun proceedWithin(chain: Interceptor.Chain, request: Request, millis: Long): Response {
        if (millis <= 0L) return chain.proceed(request)
        val expired = AtomicBoolean(false)
        val watchdog = timer.schedule({
            expired.set(true)
            chain.call().cancel()
        }, millis, TimeUnit.MILLISECONDS)
        try {
            return chain.proceed(request)
        } catch (e: IOException) {
            if (expired.get()) throw HopTimeoutException(request.url.toString(), millis).apply { initCause(e) }
            throw e
        } finally {
            watchdog.cancel(false)
        }
    }

    /** The wait for a caller that cannot suspend (OkHttp used directly): the OkHttp thread sleeps. */
    private fun pause(chain: Interceptor.Chain, millis: Long) {
        if (millis <= 0L) return
        // The call's cancel is seen during the wait (it does not interrupt the thread): it slept on up to 61 s.
        val slept = try {
            com.valoser.futacha.shared.util.sleepUnlessStopped(millis) { chain.call().isCanceled() }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Canceled").apply { initCause(e) }
        }
        if (!slept || chain.call().isCanceled()) throw IOException("Canceled")
    }

    /** The redirect to follow after [response], or null to return it (the rules of HttpPostRedirectSupport). */
    private fun nextHop(request: Request, response: Response): Request? {
        val code = response.code
        if (code !in FOLLOWED_REDIRECT_STATUSES) return null
        val location = response.header("Location")?.takeIf { it.isNotBlank() } ?: return null
        val method = request.method
        val toGet = method == "POST" && code in POST_REDIRECT_TO_GET_STATUSES
        if (!toGet && method != "GET" && method != "HEAD") return null
        val from = request.url.toString()
        // Location resolved against the hop answered: its query and fragment are Location's own (as the guard below).
        val nextUrl = runCatching { resolveUrlReference(from, location) }.getOrElse {
            throw RefusedRedirectException("Refused an ambiguous redirect hop URL")
        }
        if (request.url.isHttps && nextUrl.protocol.name != "https") return null
        if (shouldRefuseRedirectHop(from, location)) {
            throw RefusedRedirectException("Refused an ambiguous redirect hop URL")
        }
        val target = runCatching { nextUrl.buildString().toHttpUrl() }.getOrElse {
            throw RefusedRedirectException("Refused an ambiguous redirect hop URL")
        }
        val builder = request.newBuilder().url(target)
        if (toGet) {
            builder.get()
                .removeHeader("Content-Type")
                .removeHeader("Content-Length")
                .removeHeader("Transfer-Encoding")
        }
        if (request.url.host != target.host || request.url.port != target.port) builder.removeHeader("Authorization")
        return builder.build()
    }

    companion object {
        private val AUTOMATIC_RETRY_METHODS = setOf("GET", "HEAD", "OPTIONS")
        private val FOLLOWED_REDIRECT_STATUSES = setOf(301, 302, 303, 307, 308)
        private val POST_REDIRECT_TO_GET_STATUSES = setOf(301, 302, 303)

        private val timer: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "futacha-hop-timeout").apply { isDaemon = true }
        }
    }
}

internal const val IMAGE_REQUEST_TIMEOUT_MS = 90_000L

/** Ktor's `exponentialDelay()` defaults: 2^attempt seconds (2 s, 4 s), at most 60 s, plus up to 1 s of jitter. */
internal fun exponentialRetryDelayMillis(attempt: Int): Long =
    minOf(1_000.0 * 2.0.pow(attempt), 60_000.0).toLong() + Random.nextLong(0, 1_000)
