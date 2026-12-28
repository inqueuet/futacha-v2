package com.valoser.futacha.shared.ui.toshiaki

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.classic.ClassicStore
import com.valoser.futacha.shared.classic.androidCompatibilityStore
import com.valoser.futacha.shared.classic.close
import com.valoser.futacha.shared.network.http.testing.FakeHttp
import com.valoser.futacha.shared.network.http.testing.HttpStack
import com.valoser.futacha.shared.util.JvmFileSystem
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

/** A picture rule registered before the trimmed forms were made gets them once its picture is met again in a list. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OldPictureRulesTest {
    private fun jpeg(seed: Int): ByteArray {
        val random = Random(seed)
        val bitmap = Bitmap.createBitmap(300, 400, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val canvas = Canvas(bitmap).apply { drawColor(random.nextInt() or (0xFF shl 24)) }
        repeat(26) {
            paint.color = random.nextInt() or (0xFF shl 24)
            canvas.drawCircle(random.nextFloat() * 300, random.nextFloat() * 400, 20f + random.nextFloat() * 75, paint)
        }
        return ByteArrayOutputStream().also { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it)) }.toByteArray()
    }

    private val picture = jpeg(1)
    private val hash = runBlocking { requireNotNull(computeCompatImagePhashFromBytes(picture)) }
    private val forms = runBlocking { requireNotNull(computeRegisteredPictureHashes(picture)) }.trimmed

    /** Addresses of each test's own: a hash is remembered by address while the process runs, and the same ones every run. */
    @get:org.junit.Rule val testName = org.junit.rules.TestName()
    private val prefix get() = "https://pictures.example.invalid/${testName.methodName}"
    private fun rule(id: String, value: String = hash, kind: ClassicNgKind = ClassicNgKind.THREAD_IMAGE_PHASH, trimmed: List<String> = emptyList()) =
        ClassicNgRule(id, kind, "*", value, 1, "https://may.2chan.net/b/src/gone.jpg", "メモ", trimmedHashes = trimmed)

    private fun withStore(
        vararg rules: ClassicNgRule, onPicture: suspend (ClassicStore) -> Unit = {},
        block: suspend (ClassicStore, com.valoser.futacha.shared.network.http.FutachaHttp) -> Unit
    ) = runBlocking {
        val root = Files.createTempDirectory("old-rules").toFile()
        val store = androidCompatibilityStore(JvmFileSystem(root))
        try {
            store.initialize()
            rules.forEach { assertTrue(store.upsertNgRule(it)) }
            FakeHttp(HttpStack.OkHttp) { request ->
                onPicture(store)
                when {
                    request.url.endsWith("same.jpg") -> respond(picture)
                    request.url.endsWith("other.jpg") -> respond(jpeg(2))
                    else -> respondError(404)
                }
            }.use { client -> block(store, client.http) }
        } finally { store.close(); val _ = root.deleteRecursively() }
    }

    private suspend fun ClassicStore.formsById() = ngRules.first().associate { it.id to it.trimmedHashes }

    @Test fun aListThatShowsThePictureFillsTheRuleAndNothingElseOfIt() =
        withStore(rule("old"), rule("catalog", kind = ClassicNgKind.CATALOG_IMAGE_PHASH), rule("another", "00000000000000ff")) { store, http ->
            // Through the one part every list's pictures are hashed by, on the way it is used: with the rules' own flow.
            // One picture at a time: hashes are saved in the order they are computed, which two at once leave to chance.
            findImagePhashes(http, store, "test", listOf("1" to "$prefix/other.jpg", "2" to "$prefix/same.jpg"), ImagePhashFetch(concurrency = 1)) {}
            assertEquals(mapOf("old" to forms, "catalog" to forms, "another" to emptyList()), store.formsById())
            assertEquals(rule("old", trimmed = forms), store.ngRules.first().single { it.id == "old" })
        }

    @Test fun aRuleIsTriedOnceAndALookAlikeOrAPictureThatIsGoneFillsNothing() = withStore(rule("old")) { store, http ->
        val rules = OldPictureRules()
        val near = hash.dropLast(1) + (if (hash.last() == '0') '1' else '0')
        rules.complete(http, store, mapOf("$prefix/same.jpg" to near), null) { null }
        assertEquals(mapOf("old" to emptyList()), store.formsById(), "near is not the same")
        rules.complete(http, store, mapOf("$prefix/gone.jpg" to hash), null) { null }
        rules.complete(http, store, mapOf("$prefix/same.jpg" to hash), null) { null }
        assertEquals(mapOf("old" to emptyList()), store.formsById(), "tried once while the app runs")
        OldPictureRules().complete(http, store, mapOf("$prefix/gone.jpg" to hash), null) { "$prefix/same.jpg" }
        assertEquals(mapOf("old" to forms), store.formsById(), "its thumbnail stands in")
    }

    /** Deleted, or edited, while its picture is fetched: the rule does not come back, and the edit stays. */
    @Test fun whatThePersonDoesMeanwhileStays() {
        withStore(rule("old"), onPicture = { it.deleteNgRule("old") }) { store, http ->
            OldPictureRules().complete(http, store, mapOf("$prefix/same.jpg" to hash), null) { null }
            assertEquals(emptyMap(), store.formsById())
        }
        withStore(rule("old"), onPicture = { val _ = it.upsertNgRule(rule("old").copy(memo = "直した")) }) { store, http ->
            OldPictureRules().complete(http, store, mapOf("$prefix/same.jpg" to hash), null) { null }
            assertEquals(rule("old", trimmed = forms).copy(memo = "直した"), store.ngRules.first().single())
        }
    }
}
