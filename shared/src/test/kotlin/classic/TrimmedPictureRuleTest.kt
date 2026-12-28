package com.valoser.futacha.shared.classic

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.ui.toshiaki.computeCompatImagePhashFromBytes
import com.valoser.futacha.shared.ui.toshiaki.computeRegisteredPictureHashes
import com.valoser.futacha.shared.ui.toshiaki.fetchTrimmedPictureHashes
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** may 1455484452: a picture-NG rule finds the picture posted again with its edges trimmed, and no other picture. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TrimmedPictureRuleTest {
    /** A picture of its own for each seed: soft areas and shapes, as a photo or a drawing has. */
    private fun picture(seed: Int, width: Int = 480, height: Int = 640): Bitmap {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(random.nextInt() or (0xFF shl 24))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        repeat(26) {
            paint.color = random.nextInt() or (0xFF shl 24)
            canvas.drawCircle(random.nextFloat() * width, random.nextFloat() * height, 20f + random.nextFloat() * width / 4, paint)
        }
        return bitmap
    }

    private fun Bitmap.jpeg(quality: Int = 80): ByteArray =
        ByteArrayOutputStream().also { check(compress(Bitmap.CompressFormat.JPEG, quality, it)) }.toByteArray()

    private fun Bitmap.trimmed(left: Int, top: Int, right: Int, bottom: Int): Bitmap = Bitmap.createBitmap(
        this, width * left / 100, height * top / 100,
        width - width * left / 100 - width * right / 100, height - height * top / 100 - height * bottom / 100
    )

    private val cuts = buildList {
        for (percent in listOf(5, 8, 10)) {
            add(listOf(percent, 0, 0, 0)); add(listOf(0, 0, percent, 0)); add(listOf(0, percent, 0, 0)); add(listOf(0, 0, 0, percent))
            add(listOf(percent, 0, percent, 0)); add(listOf(0, percent, 0, percent)); add(listOf(percent, percent, percent, percent))
        }
    }

    @Test fun trimmedCopiesAreFoundAndOtherPicturesAreNot() = runBlocking {
        val made = (1..12).map { seed -> seed to requireNotNull(computeRegisteredPictureHashes(picture(seed).jpeg())) }
        var before = 0
        var now = 0
        var copies = 0
        for ((seed, hashes) in made) {
            assertTrue(hashes.trimmed.size in 1..MAX_COMPAT_NG_TRIMMED_HASHES)
            val source = picture(seed)
            for ((left, top, right, bottom) in cuts) {
                val copy = requireNotNull(computeCompatImagePhashFromBytes(source.trimmed(left, top, right, bottom).jpeg(60)))
                copies++
                if (SimilarPictures(listOf(hashes.whole), 8).matches(copy)) before++
                if (SimilarPictures(listOf(hashes.whole), 8, hashes.trimmed).matches(copy)) now++
            }
        }
        println("trimmed copies found: $before before, $now now, of $copies")
        assertTrue(now >= copies * 8 / 10, "$now of $copies")
        assertTrue(now > before, "the trimmed forms find nothing more than the whole picture did ($before)")
        val others = (101..220).map { requireNotNull(computeCompatImagePhashFromBytes(picture(it).jpeg())) }
        for ((seed, hashes) in made) for (threshold in listOf(8, 16)) {
            val whole = SimilarPictures(listOf(hashes.whole), threshold)
            val all = SimilarPictures(listOf(hashes.whole), threshold, hashes.trimmed)
            others.forEach { assertEquals(whole.matches(it), all.matches(it), "picture $seed met another one through a trimmed form") }
        }
    }

    @Test fun theWholeHashIsTheOneEveryPictureIsComparedBy() = runBlocking {
        for ((width, height) in listOf(480 to 640, 40 to 900, 1 to 1, 3000 to 2000)) {
            val bytes = picture(5, width, height).jpeg()
            assertEquals(computeCompatImagePhashFromBytes(bytes), computeRegisteredPictureHashes(bytes)?.whole, "$width x $height")
        }
        assertNull(computeRegisteredPictureHashes(ByteArray(0)))
        assertNull(computeRegisteredPictureHashes("not a picture".encodeToByteArray()))
    }

    @Test fun onlyThePictureOfTheRuleGivesTheForms() = runBlocking {
        val prefix = "https://example.invalid/trim-${System.nanoTime()}"
        val right = picture(1).jpeg()
        val whole = requireNotNull(computeCompatImagePhashFromBytes(right))
        FakeHttp(HttpStack.OkHttp) { request ->
            when {
                request.url.endsWith("right.jpg") -> respond(right)
                request.url.endsWith("other.jpg") -> respond(picture(2).jpeg())
                else -> respondError(404)
            }
        }.use { client ->
            suspend fun forms(vararg names: String?) = fetchTrimmedPictureHashes(client.http, whole, names.map { it?.let { name -> "$prefix/$name" } })
            val made = forms("right.jpg")
            assertTrue(made.isNotEmpty())
            assertEquals(made, forms("gone.jpg", null, "other.jpg", "right.jpg"))
            assertEquals(emptyList(), forms("gone.jpg", "other.jpg"), "a registration goes on without them")
            assertEquals(emptyList(), forms("movie.webm"))
        }
    }

    @Test fun theFormsAreStoredWithTheRuleAndARowWithoutOrWithBrokenOnesStillLoads() = runBlocking {
        val root = Files.createTempDirectory("ng-trimmed").toFile()
        val forms = List(MAX_COMPAT_NG_TRIMMED_HASHES) { it.toString(16).padStart(16, '0') }
        val rule = ClassicNgRule("a", ClassicNgKind.CATALOG_IMAGE_PHASH, "*", "00000000000000ff", 1, "https://may.2chan.net/b/src/1.jpg", "memo", trimmedHashes = forms)
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            assertTrue(store.upsertNgRule(rule))
            assertTrue(store.upsertNgRule(rule.copy(id = "b", normalizedValue = "00000000000000fe", trimmedHashes = emptyList())))
            assertEquals(mapOf("a" to forms, "b" to emptyList()), store.ngRules.first().associate { it.id to it.trimmedHashes })
        } finally { store.close() }
        val again = androidCompatibilityStore(JvmFileSystem(root))
        try {
            again.initialize()
            assertEquals(rule, again.ngRules.first().single { it.id == "a" })
        } finally { again.close(); root.deleteRecursively() }
        assertTrue(isValidCompatNgRule(rule))
        assertFalse(isValidCompatNgRule(rule.copy(trimmedHashes = forms + "0000000000000100")))
        assertFalse(isValidCompatNgRule(rule.copy(trimmedHashes = listOf("xyz"))))
        // Edited to another picture's hash: the forms of the old one go.
        assertEquals(forms, rule.trimmedHashesFor(rule.normalizedValue))
        assertEquals(emptyList(), rule.trimmedHashesFor("1111111111111111"))
    }
}
