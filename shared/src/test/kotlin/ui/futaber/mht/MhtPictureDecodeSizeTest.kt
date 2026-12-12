package com.valoser.futacha.shared.ui.futaber.mht

import com.valoser.futacha.shared.util.HeapHeadroom
import com.valoser.futacha.shared.util.NotEnoughMemoryException
import java.util.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertFailsWith

/**
 * A saved picture is decoded into one array of its decoded size, which is asked of the memory check first: for
 * quoted-printable that size is counted before anything is made (an array as large as the encoded text, then a trimmed
 * copy, passed the check of the encoded size and then ran a small heap out).
 */
class MhtPictureDecodeSizeTest {
    private val real = HeapHeadroom.available

    @AfterTest
    fun restore() {
        HeapHeadroom.available = real
    }

    private val picture = ByteArray(300_000) { (it * 7 % 256).toByte() }

    private fun quotedPrintable(bytes: ByteArray): ByteArray {
        val text = StringBuilder()
        bytes.forEachIndexed { index, b ->
            val v = b.toInt() and 0xff
            if (v in 33..126 && v != '='.code) text.append(v.toChar()) else text.append("=%02X".format(v))
            if (index % 25 == 24) text.append("=\r\n")
        }
        return text.toString().toByteArray(Charsets.US_ASCII)
    }

    @Test
    fun everyEncodingDecodesExactly() {
        val raw = picture
        assertContentEquals(picture, FutaberMhtReader.decodeBody(raw, 0, raw.size, "binary"))
        val b64 = Base64.getMimeEncoder().encode(picture)
        assertContentEquals(picture, FutaberMhtReader.decodeBody(b64, 0, b64.size, "base64"))
        val qp = quotedPrintable(picture)
        assertContentEquals(picture, FutaberMhtReader.decodeBody(qp, 0, qp.size, "quoted-printable"))
    }

    @Test
    fun theDecodedSizeIsAskedForBeforeTheArrayIsMade() {
        // About 30 MiB of "=41" decodes to 10 MiB: with 12 MiB left it fits (the encoded size would not have).
        val encoded = ByteArray(30 * 1024 * 1024).also { for (i in it.indices step 3) { it[i] = '='.code.toByte(); it[i + 1] = '4'.code.toByte(); it[i + 2] = '1'.code.toByte() } }
        HeapHeadroom.available = { 12L * 1024 * 1024 }
        val decoded = FutaberMhtReader.decodeBody(encoded, 0, encoded.size, "quoted-printable")
        kotlin.test.assertEquals(10 * 1024 * 1024, decoded.size)

        // With less left than the decoded size, it is refused before anything is made, for every encoding.
        HeapHeadroom.available = { 9L * 1024 * 1024 }
        assertFailsWith<NotEnoughMemoryException> { FutaberMhtReader.decodeBody(encoded, 0, encoded.size, "quoted-printable") }
        val big = ByteArray(10 * 1024 * 1024)
        assertFailsWith<NotEnoughMemoryException> { FutaberMhtReader.decodeBody(big, 0, big.size, "binary") }
        val b64 = Base64.getEncoder().encode(big)
        assertFailsWith<NotEnoughMemoryException> { FutaberMhtReader.decodeBody(b64, 0, b64.size, "base64") }
    }
}
