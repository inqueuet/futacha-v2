package com.valoser.futacha.shared.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.test.*
import com.valoser.futacha.shared.network.http.isAllowedImageRequest

class ImageRequestPolicyTest {
    @Test fun staticMediaIncludesUploadersAndPreservesSignedQueries() {
        for (url in listOf("https://may.2chan.net/b/thumb/123s.jpg", "https://dec.2chan.net/up2/src/fu123.png", "https://cdn.example.com/files/my%20image.webp?sig=opaque%2Fvalue", "https://media.example.com/clip.webm")) {
            assertTrue(isAllowedImageRequest("GET", url.toHttpUrl()), url)
            assertTrue(isAllowedImageRequest("HEAD", url.toHttpUrl()), url)
            assertFalse(isAllowedImageRequest("POST", url.toHttpUrl()), url)
        }
    }
    @Test fun rejectStateChangingScriptsIncludingEncodedRedirectTargets() {
        for (path in listOf("/sd.php?b.123", "/del.php", "/sd.php/fake.jpg", "/sd%2ephp/fake.jpg", "/sd%252ephp/fake.jpg", "/script.cgi/image.jpg")) {
            assertFalse(isAllowedImageRequest("GET", "https://may.2chan.net$path".toHttpUrl()), path)
        }
    }
}
