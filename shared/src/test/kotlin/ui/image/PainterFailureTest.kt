package com.valoser.futacha.shared.ui.image

import coil3.compose.AsyncImagePainter
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
class PainterFailureTest {
    private val context = org.robolectric.RuntimeEnvironment.getApplication()
    private fun request(data: String, key: String? = null) =
        ImageRequest.Builder(context).data(data).apply { if (key != null) memoryCacheKey(key) }.build()
    private fun errorOf(request: ImageRequest, failure: Throwable) =
        AsyncImagePainter.State.Error(null, ErrorResult(null, request, failure))

    /** The error of the request before (a candidate stepped past, a retry with a new key) is not this request's. */
    @Test
    fun onlyTheShownRequestsErrorIsItsFailure() {
        val failure = IllegalStateException("404")
        val cat = request("https://may.2chan.net/b/cat/1s.jpg")
        val thumb = request("https://may.2chan.net/b/thumb/1s.jpg")
        assertEquals(failure, errorOf(cat, failure).failureOf(cat))
        assertEquals(failure, errorOf(cat, failure).failureOf(cat.newBuilder().build()), "a copy Coil made of it")
        assertEquals(failure, errorOf(cat, failure).failureOf(cat.data))
        assertNull(errorOf(cat, failure).failureOf(thumb))
        assertNull(errorOf(cat, failure).failureOf(thumb.data))
        assertNull(errorOf(request("u", "retry-0"), failure).failureOf(request("u", "retry-1")))
        assertNull(AsyncImagePainter.State.Empty.failureOf(cat))
    }
}
