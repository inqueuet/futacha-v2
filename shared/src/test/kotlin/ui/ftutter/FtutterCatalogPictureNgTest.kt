package com.valoser.futacha.shared.ui.ftutter

import com.valoser.futacha.shared.classic.ClassicImagePhash
import com.valoser.futacha.shared.classic.ClassicNgKind
import com.valoser.futacha.shared.classic.ClassicNgRule
import com.valoser.futacha.shared.model.CatalogItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** ふたったー風のカタログの画像NG：他のモードと共有のルールが、板ごとに、題名のNGの後の一覧に効く。 */
class FtutterCatalogPictureNgTest {
    private fun item(id: String, picture: Boolean = true) = CatalogItem(
        id = id, title = "題$id", thumbnailUrl = if (picture) "https://may.2chan.net/b/cat/$id.jpg" else null,
        fullImageUrl = null, threadUrl = "https://may.2chan.net/b/res/$id.htm", replyCount = 1
    )
    private fun rule(kind: ClassicNgKind, value: String, scope: String) =
        ClassicNgRule(id = "$kind-$value-$scope", kind = kind, scopeKey = scope, normalizedValue = value, createdAtEpochMillis = 1L)
    private fun ng(vararg rules: ClassicNgRule, scope: String? = "may-b", registered: MutableList<String> = mutableListOf()) =
        FtutterCatalogPictureNg.of("https://may.2chan.net/b/", scope, rules.toList(), null, null, null) { registered += it.id }
    private val hash = "0123456789abcdef"
    private val shown = FtutterCatalogNgResult(listOf(item("1"), item("2"), item("3"), item("4", picture = false)), mapOf("x" to "語"), listOf(item("9")))

    @Test fun theRulesOfThisBoardAndOfEveryBoardApplyAndNoOthers() {
        val made = ng(
            rule(ClassicNgKind.CATALOG_IMAGE_PHASH, hash, "may-b"), rule(ClassicNgKind.CATALOG_IMAGE_PHASH, "fedcba9876543210", "*"),
            rule(ClassicNgKind.CATALOG_IMAGE_PHASH, "1111111111111111", "img-b"),
            rule(ClassicNgKind.THREAD_IMAGE_PHASH, "2222222222222222", "*"), rule(ClassicNgKind.CATALOG_WORD, "題1", "*"),
        )
        assertEquals(listOf(hash, "fedcba9876543210"), made.source.phashRules.map { it.normalizedValue })
        assertEquals(ClassicImagePhash.DEFAULT_THRESHOLD, made.source.threshold)
        assertEquals(shown, ftutterApplyPictureNg(shown, made, emptySet()), "a word rule is not a picture's")
        // A board the shared store has no place for: only the rules of every board, and nothing to register.
        val unofficial = ng(rule(ClassicNgKind.CATALOG_IMAGE_PHASH, hash, "may-b"), rule(ClassicNgKind.CATALOG_IMAGE_PHASH, "fedcba9876543210", "*"), scope = null)
        assertEquals(listOf("fedcba9876543210"), unofficial.source.phashRules.map { it.normalizedValue })
        assertFalse(unofficial.canRegister(item("1")))
    }

    @Test fun aSimilarOrTheSamePictureTakesItsThreadToTheNgListWithItsReason() {
        val made = ng(rule(ClassicNgKind.CATALOG_IMAGE_PHASH, hash, "may-b"), rule(ClassicNgKind.CATALOG_IMAGE, "https://may.2chan.net/b/cat/3.jpg", "*"))
        val result = ftutterApplyPictureNg(shown, made, setOf("2"))
        assertEquals(listOf("1", "4"), result.items.map { it.id })
        assertEquals(listOf("9", "2", "3"), result.ngRemoved.map { it.id })
        assertEquals(setOf("2", "3").map { "https://may.2chan.net/b/res/$it.htm" }.toSet(), result.pictureRemoved)
        assertEquals(shown.pickupWords, result.pickupWords)
        assertEquals(shown, ftutterApplyPictureNg(shown, null, setOf("2")), "the extension is off")
    }

    @Test fun onlyAThreadWithAPictureCanBeRegistered() {
        val registered = mutableListOf<String>()
        val made = ng(registered = registered)
        assertFalse(made.hidesSomething)
        assertTrue(made.canRegister(item("1")))
        assertFalse(made.canRegister(item("4", picture = false)))
        made.onRegister(item("1"))
        assertEquals(listOf("1"), registered)
    }
}
