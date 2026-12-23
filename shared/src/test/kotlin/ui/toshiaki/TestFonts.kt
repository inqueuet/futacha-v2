package com.valoser.futacha.shared.ui.toshiaki

/**
 * A whole font of [tables], each of 4 bytes that hold [mark] (to tell one font from another), as the format writes it;
 * [cut] drops bytes at the end. For every test that changes the shared font: a few made-up bytes are refused as no font,
 * and a test that expects its own failure then passes with that refusal, having tried nothing.
 */
internal fun testFont(
    mark: Int = 7, tables: List<String> = listOf("cmap", "head", "hhea", "hmtx", "maxp"), signature: Int = 0x00010000, cut: Int = 0,
): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val data = java.io.DataOutputStream(out)
    data.writeInt(signature); data.writeShort(tables.size); repeat(3) { data.writeShort(0) }
    tables.forEachIndexed { index, name ->
        data.writeBytes(name); data.writeInt(0); data.writeInt(12 + tables.size * 16 + index * 4); data.writeInt(4)
    }
    repeat(tables.size) { data.writeInt(mark) }
    return out.toByteArray().let { it.copyOf(it.size - cut) }
}
