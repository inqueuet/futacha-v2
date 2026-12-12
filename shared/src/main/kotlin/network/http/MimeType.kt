package com.valoser.futacha.shared.network.http

/**
 * Phase 14 11-D1c: a media type's type and subtype, read as Ktor 3.6.2's `ContentType.parse` read them (the last
 * comma-separated item of the header value; blank or `*` is any; type and subtype trimmed; a space or an extra slash
 * in either, or an empty one, is an error). Parameters are not kept: nothing in the app read them, and the one place
 * that sends a parsed type (the image search upload) only parses values that have none, so [toString] gives the same
 * text Ktor's toString gave there. [matches] is Ktor's `match` for a pattern without parameters.
 *
 * Derived from Ktor 3.6.2 ktor-http (Copyright 2014-2026 JetBrains s.r.o and contributors, Apache License 2.0).
 */
class MimeType private constructor(val type: String, val subtype: String) {
    override fun toString(): String = "$type/$subtype"

    /** Ktor's ContentType equality: type and subtype compared without case. */
    override fun equals(other: kotlin.Any?): Boolean =
        other is MimeType && type.equals(other.type, ignoreCase = true) && subtype.equals(other.subtype, ignoreCase = true)

    override fun hashCode(): Int = 31 * type.lowercase().hashCode() + subtype.lowercase().hashCode()

    fun matches(pattern: MimeType): Boolean =
        (pattern.type == "*" || pattern.type.equals(type, ignoreCase = true)) &&
            (pattern.subtype == "*" || pattern.subtype.equals(subtype, ignoreCase = true))

    companion object {
        val Any = MimeType("*", "*")
        val OctetStream = MimeType("application", "octet-stream")
        val Html = MimeType("text", "html")
        val Jpeg = MimeType("image", "jpeg")
        val Png = MimeType("image", "png")
        val Gif = MimeType("image", "gif")
        val Mp4 = MimeType("video", "mp4")

        fun parse(value: String): MimeType {
            if (value.isBlank()) return Any
            val parts = lastHeaderItemValue(value)
            val slash = parts.indexOf('/')
            if (slash == -1) {
                if (parts.trim() == "*") return Any
                throw BadContentTypeFormatException(value)
            }
            val type = parts.take(slash).trim()
            val subtype = parts.substring(slash + 1).trim()
            if (type.isEmpty() || ' ' in type || ' ' in subtype || subtype.isEmpty() || '/' in subtype) throw BadContentTypeFormatException(value)
            return MimeType(type, subtype)
        }

        /** The value (before any `;`) of the last item of a header value, split on commas as Ktor's parseHeaderValue split it. */
        private fun lastHeaderItemValue(text: String): String {
            var position = 0
            var last = ""
            while (position <= text.lastIndex) {
                val start = position
                var valueEnd: Int? = null
                var ended = false
                while (position <= text.lastIndex) {
                    when (text[position]) {
                        ',' -> {
                            last = text.substring(start, valueEnd ?: position).trim()
                            position++
                            ended = true
                            break
                        }
                        ';' -> {
                            if (valueEnd == null) valueEnd = position
                            position = skipParameter(text, position + 1)
                        }
                        else -> position++
                    }
                }
                if (!ended) last = text.substring(start, valueEnd ?: position).trim()
            }
            return last
        }

        private fun skipParameter(text: String, start: Int): Int {
            var position = start
            while (position <= text.lastIndex) {
                when (text[position]) {
                    '=' -> return skipParameterValue(text, position + 1)
                    ';', ',' -> return position
                    else -> position++
                }
            }
            return position
        }

        private fun skipParameterValue(value: String, start: Int): Int {
            if (value.length == start) return start
            var position = start
            if (value[start] == '"') {
                position = start + 1
                while (position <= value.lastIndex) {
                    val c = value[position]
                    if (c == '"' && nextIsDelimiterOrEnd(value, position)) return position + 1
                    if (c == '\\' && position < value.lastIndex) {
                        position += 2
                        continue
                    }
                    position++
                }
                return position
            }
            while (position <= value.lastIndex) {
                when (value[position]) {
                    ';', ',' -> return position
                    else -> position++
                }
            }
            return position
        }

        private fun nextIsDelimiterOrEnd(text: String, start: Int): Boolean {
            var position = start + 1
            while (position < text.length && text[position] == ' ') position++
            return position == text.length || text[position] == ';' || text[position] == ','
        }
    }
}

/** A media type that does not read as `type/subtype` (Ktor's exception of the same name and message). */
class BadContentTypeFormatException(value: String) : Exception("Bad Content-Type format: $value")
