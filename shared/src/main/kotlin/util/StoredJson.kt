package com.valoser.futacha.shared.util

import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer

/**
 * A stored text with one key twice in the same object. The JSON reader keeps the last one without a word, so
 * `{"version":2,"version":1}` read as version 1, and the other order as version 2: what a stored format says must not
 * depend on which copy of a key comes last. It is a [SerializationException], so every reader already treats it as text
 * that cannot be decoded (kept, read-only, or set aside, as each format does for damaged text).
 */
internal class RepeatedJsonKeyException(val key: String) : SerializationException("a key appears twice in one object")

/**
 * Decodes a stored format (one this app wrote, with a version) after checking that no object repeats a key. Every
 * versioned stored format is read through this (`StoredJsonArchitectureTest`).
 *
 * The check is one pass over the text before the decode: no copy of the text, a set of the keys of each object still
 * open (one per nesting level, dropped as the object closes). Keys are compared after their escapes are read, so
 * `"version"` and `"\u0076ersion"` are the same key.
 */
internal fun <T> Json.decodeStored(deserializer: DeserializationStrategy<T>, text: String): T {
    firstRepeatedJsonKey(text)?.let { throw RepeatedJsonKeyException(it) }
    return decodeFromString(deserializer, text)
}

internal inline fun <reified T> Json.decodeStored(text: String): T = decodeStored(serializersModule.serializer<T>(), text)

/** The first key found twice in one object of [text], or null. Text that is not JSON gives null (the decode then fails). */
internal fun firstRepeatedJsonKey(text: String): String? {
    // One entry per open object or array: the keys seen so far for an object, null for an array.
    val open = ArrayList<HashSet<String>?>()
    var expectKey = false
    var i = 0
    while (i < text.length) {
        when (text[i]) {
            '{' -> { open += HashSet<String>(); expectKey = true }
            '[' -> { open += null; expectKey = false }
            '}', ']' -> { open.removeLastOrNull(); expectKey = false }
            ',' -> expectKey = open.lastOrNull() != null
            '"' -> {
                val (value, end) = readJsonString(text, i) ?: return null
                val keys = open.lastOrNull()
                if (expectKey && keys != null && !keys.add(value)) return value
                expectKey = false
                i = end
            }
        }
        i++
    }
    return null
}

/** The string starting at [start] (a quote), escapes read, and the index of its closing quote; null when it never ends. */
private fun readJsonString(text: String, start: Int): Pair<String, Int>? {
    val out = StringBuilder()
    var i = start + 1
    while (i < text.length) {
        val c = text[i]
        when {
            c == '"' -> return out.toString() to i
            c == '\\' && i + 1 < text.length -> {
                when (val e = text[i + 1]) {
                    'u' -> {
                        val hex = text.substring(i + 2, minOf(i + 6, text.length)).toIntOrNull(16) ?: return null
                        out.append(hex.toChar()); i += 4
                    }
                    'b' -> out.append('\b')
                    'f' -> out.append('\u000C')
                    'n' -> out.append('\n')
                    'r' -> out.append('\r')
                    't' -> out.append('\t')
                    else -> out.append(e)
                }
                i += 2
                continue
            }
            else -> out.append(c)
        }
        i++
    }
    return null
}
