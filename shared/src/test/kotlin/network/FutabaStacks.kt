package com.valoser.futacha.shared.network

import com.valoser.futacha.shared.network.http.FutabaHopInterceptor
import com.valoser.futacha.shared.network.http.imageUse
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.FakeHttpScope
import com.valoser.futacha.shared.network.http.testing.FakeRequest
import com.valoser.futacha.shared.network.http.testing.FakeResponse
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.repository.InMemoryFileSystem

/**
 * 10-4: the Futaba and image clients over a [FakeHttp], for the pin tests: the root client with
 * [FutabaHopInterceptor] (10-9: OkHttp only; the Ktor plugin setups are gone).
 */
internal fun futabaFake(
    stack: HttpStack,
    storage: PersistentCookieStorage? = null,
    handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse,
): FakeHttp = FakeHttp(
    stack,
    okHttp = { addInterceptor(FutabaHopInterceptor(storage ?: memoryCookies())) },
    handler = handler,
)

internal fun imageFake(
    stack: HttpStack,
    storage: PersistentCookieStorage = memoryCookies(),
    handler: suspend FakeHttpScope.(FakeRequest) -> FakeResponse,
): FakeHttp = FakeHttp(stack, okHttp = { imageUse(storage) }, handler = handler)

internal fun memoryCookies() = PersistentCookieStorage(InMemoryFileSystem(), "cookies.json")

/** The send limit: the hop interceptor's TooManySendsException (Ktor's SendCountExceedException until 10-9). */
internal inline fun assertTooManySends(@Suppress("UNUSED_PARAMETER") stack: HttpStack, block: () -> Unit) {
    val e = kotlin.test.assertFails(block)
    kotlin.test.assertIs<com.valoser.futacha.shared.network.http.TooManySendsException>(e)
}
