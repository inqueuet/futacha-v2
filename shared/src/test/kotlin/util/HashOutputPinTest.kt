package com.valoser.futacha.shared.util

import com.valoser.futacha.shared.classic.archiveSha256
import com.valoser.futacha.shared.network.aimoge.sha384
import com.valoser.futacha.shared.state.buildAppLockPasswordHash
import com.valoser.futacha.shared.state.verifyAppLockPassword
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Phase 14 stage 4 (11-S5): the app's three hand-written hashes (the app lock's SHA-256, the archive report's SHA-256,
 * あいもげ's SHA-384), pinned before they are replaced by the platform's. The expected values come from Python's
 * hashlib, not from the code under test; the inputs cross the padding boundaries (55/56, 63/64, 111/112, 127/128
 * bytes). A stored app-lock hash must keep verifying.
 */
class HashOutputPinTest {
    private fun bytes(size: Int) = ByteArray(size) { ((it * 7) and 255).toByte() }

    private val sha256 = mapOf(
        0 to "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
        1 to "6e340b9cffb37a989ca544e6bb780a2c78901d3fb33738768511a30617afa01d",
        55 to "576a1bf8d4478657e6dc4af9398544765c2a92cde28478b019235cfed315fc09",
        56 to "9b20501dfd1d99161c257950f3444f3e49230c351c5c8e0943ef369f85f5205d",
        63 to "30b345906b493f06f69444b6521113511c242f30e29840462950035043682f1e",
        64 to "d8bc63b4fc1156e5e7d95a418b9bf54cd3174bedbc2db40f74895349b229b3c0",
        111 to "d80a22461ae74d8e6944001e255f9e47eca17702b1dc987238d78e6e1ea3e342",
        112 to "a4ecd1e6c38e9d976d0cef32d899be35eb83c98d46b4dbfd68a1560f83b786a2",
        127 to "67d79933e3c9aa8e89f481e071cfca1e9a16c09d7263b5efa3bb01f1a9f8d065",
        128 to "54c9eb041badfd7064645067b107661fed6113197ce2dd066ba69618abd3732f",
        1000 to "89f4ff56a25dd1db06a4ce6033603775d705fb96f30f8693733fef602a1ca532",
    )

    private val sha384 = mapOf(
        0 to "38b060a751ac96384cd9327eb1b1e36a21fdb71114be07434c0cc7bf63f6e1da274edebfe76f65fbd51ad2f14898b95b",
        1 to "bec021b4f368e3069134e012c2b4307083d3a9bdd206e24e5f0d86e13d6636655933ec2b413465966817a9c208a11717",
        55 to "68a572a7629b55660e2b4403c105436ccf58c408a5a68695b16162666d5ea360ab361b631ae6683d5024cf973c0c5269",
        56 to "7c1bb2be687d492dcd4d6edf1f9eee68829d8e348f9d812344f082c27c18c711d04a88abc1f0577203d060ff63678d5a",
        63 to "7e9118995a30ce02c6a3dd15dfd64736ae074abd614d1e467336f1aa06fc3c2cb886448fe50db05ce0121319893d1da6",
        64 to "a1b7ea028cb6abc58ee795f43c0ae1916d41fd9dc7210dbc24b56ad78ece7493f5b3137887ba4c9ad6f51f00b2ce7a73",
        111 to "0e07dbe3a06921ecf592290797728554366c98285033aa79394dd6f7a39e20d5acb14eb307cb4e3dc28bb99a122c43e7",
        112 to "44716227fafa9d5b225200d1ac73a37c574dd7a890433be121e7aa2143a921a7282a49053bb5a921c2d11d89efe44e63",
        127 to "101b507234e59db36edd7f903eb3adbf0b5a6abb3f305be500de8556d37d5b142a2736ac437a1eae9bc930d58ab12b21",
        128 to "1f2e7f5020a66aaf910acce311ebeef5293d0b52cd6bc9ca281192c14ae35f1229cf8071ca311e282c3276b2a9a205d5",
        1000 to "81003a03bf67b8523ba96128e711facaac9f7a01ac065d3a2a83832eef6a237814d36ba50696e09a31424a2eaedd9e57",
    )

    /** (password, salt) -> the digest part of "sha256-v1:salt:digest", SHA-256 of "salt:password". */
    private val appLock = listOf(
        Triple("1234", "00112233445566778899aabbccddeeff", "8ea092a8015b7f4e96d99819caed8bb5ddcd0f636cf2d11aff9a5a3c51cc2ff8"),
        Triple("パスワード日本語", "abc", "ea001f7280d9928184d3c37320b9a242511f6b748666ec776a0aeac550c6ad03"),
        Triple("x".repeat(54), "y", "15bd444af0e86fdc2d0146f0253d119a08bae03d70dba7c51d945a68e46e95a6"),
        Triple("x".repeat(55), "y", "c98a0f55fca41db1d2573944298915226ada123c04a50b110f8e4425273daf7e"),
        Triple("x".repeat(62), "y", "1de46ee68a4e8b34fc87d3619777ce62b864eb1ba5d53e188109355f09fc90fd"),
        // The longest password with a salt as the app makes them (16 bytes, 32 hex digits).
        Triple("p".repeat(256), "0123456789abcdef0123456789abcdef", "47118c273910946fb5ab57f5317045c53a120d6b2140e0252e4c1a527f2c210c"),
    )

    @Test fun archiveReportSha256() = sha256.forEach { (size, hex) -> assertEquals(hex, archiveSha256(bytes(size)), "size $size") }

    @Test fun aimogeSha384() = sha384.forEach { (size, hex) ->
        assertEquals(hex, sha384(bytes(size)).joinToString("") { "%02x".format(it) }, "size $size")
    }

    @Test fun appLockHashesAreTheSameAndStoredOnesStillVerify() = appLock.forEach { (password, salt, digest) ->
        val stored = "sha256-v1:$salt:$digest"
        assertEquals(stored, buildAppLockPasswordHash(password, salt))
        assertTrue(verifyAppLockPassword(password, stored), "a stored hash no longer verifies: ${password.take(8)}")
    }
}
