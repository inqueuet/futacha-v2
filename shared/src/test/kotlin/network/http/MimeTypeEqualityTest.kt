package com.valoser.futacha.shared.network.http

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** Two equal media types have one hash, and matching follows the same equality (ASCII case only). */
class MimeTypeEqualityTest {
    /** ı (dotless i), İ, the Kelvin sign and ſ fold to ASCII letters under Unicode case rules; ASCII names do not. */
    private val letters = "iIıİkKKsSſpngPNGmaeMAE".toList()

    @Test fun equalTypesHaveOneHashForSeededNames() {
        val random = Random(31)
        fun name() = String(CharArray(random.nextInt(1, 6)) { letters[random.nextInt(letters.size)] })
        val types = List(400) { MimeType.parse("${name()}/${name()}") }
        var equalPairs = 0
        for (a in types) for (b in types) {
            if (a == b) {
                equalPairs++
                assertEquals(a.hashCode(), b.hashCode(), "$a == $b")
                assertTrue(b == a)
                assertTrue(a.matches(b) && b.matches(a), "$a and $b are equal but do not match")
            } else {
                assertTrue(!a.matches(b), "$a matches $b but they are not equal")
            }
        }
        assertTrue(equalPairs > types.size, "the sweep found equal pairs other than each with itself")
    }

    @Test fun asciiCaseIsIgnoredAndOtherLettersAreNot() {
        assertEquals(MimeType.parse("IMAGE/PNG"), MimeType.Png)
        assertEquals(MimeType.parse("Image/Png").hashCode(), MimeType.Png.hashCode())
        assertTrue(MimeType.parse("IMAGE/PNG").matches(MimeType.parse("image/*")))
        assertNotEquals(MimeType.parse("ımage/png"), MimeType.parse("IMAGE/png"))
        assertNotEquals(MimeType.parse("İmage/png"), MimeType.Png)
        assertNotEquals(MimeType.parse("image/Key"), MimeType.parse("image/key"))
        assertEquals(setOf(MimeType.Png), setOf(MimeType.parse("image/png"), MimeType.parse("IMAGE/png")))
        // Names mixing ASCII capitals with letters that fold to ASCII under Unicode's rules.
        assertNotEquals(MimeType.parse("İMAGE/png"), MimeType.Png)
        assertNotEquals(MimeType.parse("image/\u212AEY"), MimeType.parse("image/key"))
        assertNotEquals(MimeType.parse("ımage/PNG"), MimeType.parse("image/png"))
        // Matching follows the same equality: a type equal only under Unicode's folding does not match.
        assertTrue(!MimeType.parse("ımage/png").matches(MimeType.parse("IMAGE/png")))
        assertTrue(!MimeType.parse("image/png").matches(MimeType.parse("image/PNſ")))
        assertTrue(!MimeType.parse("İMAGE/png").matches(MimeType.parse("image/*")))
    }
}
