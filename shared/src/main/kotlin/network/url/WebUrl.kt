/*
 * Phase 14 11-D1c: the URL reading the app keeps from Ktor 3.6.2 (ktor-http; Copyright 2014-2026 JetBrains s.r.o and
 * contributors, Apache License 2.0), cut down from the copy in network/web to the parser, the builder and the fields
 * the app uses. It stays the app's own (not OkHttp's HttpUrl) because its answers become stored keys and guard
 * decisions: Ktor keeps the host's case and non-ASCII hosts as written, keeps `..` and a raw query, reads a string
 * without a scheme as a path on http://localhost, and ends the authority at `\` (see docs/v2-phase14-result.md
 * 11-D1b・c). The results are those of the copy it replaces (WebUrlTest, UrlWireFormatPinTest, the Ktor goldens).
 */

package com.valoser.futacha.shared.network.url

import com.valoser.futacha.shared.network.cookie.lowercaseAscii

const val DEFAULT_PORT: Int = 0

data class URLProtocol(val name: String, val defaultPort: Int) {
    init {
        require(name.all { it.lowercaseChar() == it }) { "All characters should be lower case" }
    }

    companion object {
        val HTTP = URLProtocol("http", 80)
        val HTTPS = URLProtocol("https", 443)
        private val byName = listOf(HTTP, HTTPS, URLProtocol("ws", 80), URLProtocol("wss", 443), URLProtocol("socks", 1080)).associateBy { it.name }

        fun createOrDefault(name: String): URLProtocol = name.lowercaseAscii().let { byName[it] ?: URLProtocol(it, DEFAULT_PORT) }
    }
}

/**
 * Query or form parameters: names compare without case (the first spelling is kept), values stay in order and are
 * grouped under the first appearance of their name, as Ktor's Parameters were.
 */
open class Parameters internal constructor(internal val items: MutableList<Pair<String, MutableList<String>>>) {
    protected fun indexOf(name: String): Int = items.indexOfFirst { it.first.equals(name, ignoreCase = true) }

    operator fun get(name: String): String? = getAll(name)?.firstOrNull()
    fun getAll(name: String): List<String>? = indexOf(name).takeIf { it >= 0 }?.let { items[it].second }
    operator fun contains(name: String): Boolean = indexOf(name) >= 0
    fun names(): Set<String> = items.mapTo(LinkedHashSet()) { it.first }
    fun isEmpty(): Boolean = items.isEmpty()
    fun entries(): Set<Map.Entry<String, List<String>>> =
        items.mapTo(LinkedHashSet()) { java.util.AbstractMap.SimpleImmutableEntry(it.first, it.second.toList()) }
    fun forEach(body: (String, List<String>) -> Unit) = items.forEach { (name, values) -> body(name, values) }

    /** `name=value&…` in the grouped order, each written with [encodeURLParameter] (`+` for a space). */
    fun formUrlEncode(): String = entries().flatMap { (name, values) -> values.map { name to it } }.formUrlEncode()

    companion object {
        val Empty: Parameters = Parameters(mutableListOf())

        fun build(block: ParametersBuilder.() -> Unit): Parameters = ParametersBuilder().apply(block).build()
    }
}

class ParametersBuilder : Parameters(mutableListOf()) {
    private fun listFor(name: String): MutableList<String> {
        val index = indexOf(name)
        if (index >= 0) return items[index].second
        return mutableListOf<String>().also { items += name to it }
    }

    fun append(name: String, value: String) {
        listFor(name) += value
    }

    fun appendAll(name: String, values: Iterable<String>) {
        listFor(name).addAll(values)
    }

    fun appendAll(other: Parameters) = other.forEach { name, values -> appendAll(name, values) }

    operator fun set(name: String, value: String) {
        listFor(name).apply { clear(); add(value) }
    }

    fun remove(name: String) {
        val index = indexOf(name)
        if (index >= 0) items.removeAt(index)
    }

    fun clear() = items.clear()

    fun build(): Parameters = Parameters(items.mapTo(mutableListOf()) { it.first to it.second.toMutableList() })
}

/** A query string read into parameters; with [decode] names and values are percent-decoded (`+` is a space in values). */
fun parseQueryString(query: String, startIndex: Int = 0, limit: Int = 1000, decode: Boolean = true): Parameters {
    if (startIndex > query.lastIndex) return Parameters.Empty
    val builder = ParametersBuilder()
    var count = 0
    var nameIndex = startIndex
    var equalIndex = -1
    fun appendParam(endIndex: Int) {
        if (equalIndex == -1) {
            val start = trimStart(nameIndex, endIndex, query)
            val end = trimEnd(start, endIndex, query)
            if (end > start) {
                val name = if (decode) query.decodeURLQueryComponent(start, end) else query.substring(start, end)
                builder.appendAll(name, emptyList())
            }
            return
        }
        val start = trimStart(nameIndex, equalIndex, query)
        val nameEnd = trimEnd(start, equalIndex, query)
        if (nameEnd > start) {
            val name = if (decode) query.decodeURLQueryComponent(start, nameEnd) else query.substring(start, nameEnd)
            val valueStart = trimStart(equalIndex + 1, endIndex, query)
            val valueEnd = trimEnd(valueStart, endIndex, query)
            val value = if (decode) query.decodeURLQueryComponent(valueStart, valueEnd, plusIsSpace = true) else query.substring(valueStart, valueEnd)
            builder.append(name, value)
        }
    }
    for (index in startIndex..query.lastIndex) {
        if (count == limit) return builder.build()
        when (query[index]) {
            '&' -> {
                appendParam(index)
                nameIndex = index + 1
                equalIndex = -1
                count++
            }
            '=' -> if (equalIndex == -1) equalIndex = index
        }
    }
    if (count == limit) return builder.build()
    appendParam(query.length)
    return builder.build()
}

private fun trimEnd(start: Int, end: Int, text: CharSequence): Int {
    var index = end
    while (index > start && text[index - 1].isWhitespace()) index--
    return index
}

private fun trimStart(start: Int, end: Int, text: CharSequence): Int {
    var index = start
    while (index < end && text[index].isWhitespace()) index++
    return index
}

private val ROOT_PATH = listOf("")

/** The decoded view of a builder's encoded query (Ktor's UrlDecodedParametersBuilder), for the calls the app makes. */
class DecodedParameters internal constructor(private val encoded: ParametersBuilder) {
    operator fun get(name: String): String? = encoded[name.encodeURLParameter()]?.decodeURLQueryComponent(plusIsSpace = true)
    fun append(name: String, value: String) = encoded.append(name.encodeURLParameter(), value.encodeURLParameter(spaceToPlus = true))
    fun remove(name: String) = encoded.remove(name.encodeURLParameter())
    fun clear() = encoded.clear()
    fun isEmpty(): Boolean = encoded.isEmpty()

    internal fun build(): Parameters = Parameters.build {
        encoded.forEach { name, values -> appendAll(name.decodeURLQueryComponent(), values.map { it.decodeURLQueryComponent(plusIsSpace = true) }) }
    }
}

class URLBuilder(
    var host: String = "",
    port: Int = DEFAULT_PORT,
) {
    var port: Int = port
        set(value) {
            require(value in 0..65535) { "Port must be between 0 and 65535, or $DEFAULT_PORT if not set. Provided: $value" }
            field = value
        }
    var protocolOrNull: URLProtocol? = null
    var protocol: URLProtocol
        get() = protocolOrNull ?: URLProtocol.HTTP
        set(value) {
            protocolOrNull = value
        }
    var encodedUser: String? = null
    var encodedPassword: String? = null
    var encodedFragment: String = ""
    var trailingQuery: Boolean = false
    var encodedPathSegments: List<String> = emptyList()
    val pathSegments: List<String> get() = encodedPathSegments.map { it.decodeURLPart() }
    var encodedParameters: ParametersBuilder = ParametersBuilder()
        set(value) {
            field = value
            parameters = DecodedParameters(value)
        }
    var parameters: DecodedParameters = DecodedParameters(encodedParameters)
        private set

    var encodedPath: String
        get() = when {
            encodedPathSegments.isEmpty() -> ""
            encodedPathSegments.size == 1 -> encodedPathSegments.first().ifEmpty { "/" }
            else -> encodedPathSegments.joinToString("/")
        }
        set(value) {
            encodedPathSegments = when {
                value.isBlank() -> emptyList()
                value == "/" -> ROOT_PATH
                else -> value.split('/')
            }
        }

    val authority: String
        get() = buildString {
            appendUserAndPassword(encodedUser, encodedPassword)
            append(host)
            if (port != DEFAULT_PORT && port != protocol.defaultPort) append(":").append(port)
        }

    fun buildString(): String {
        applyOrigin()
        return render()
    }

    override fun toString(): String = render()

    fun build(): Url {
        applyOrigin()
        return Url(
            protocolOrNull = protocolOrNull,
            host = host,
            specifiedPort = port,
            rawSegments = pathSegments,
            parameters = parameters.build(),
            fragment = encodedFragment.decodeURLQueryComponent(),
            user = encodedUser?.decodeURLPart(),
            password = encodedPassword?.decodeURLPart(),
            trailingQuery = trailingQuery,
            urlString = buildString(),
        )
    }

    private fun applyOrigin() {
        if (host.isNotEmpty() || protocol.name == "file") return
        // URLBuilder.origin on the JVM: http://localhost
        host = "localhost"
        if (protocolOrNull == null) protocolOrNull = URLProtocol.HTTP
    }

    private fun render(): String = buildString {
        append(protocol.name)
        when (protocol.name) {
            "file" -> {
                append("://").append(host)
                if (!encodedPath.startsWith('/')) append('/')
                append(encodedPath)
                appendFullPath("", encodedParameters, trailingQuery)
            }
            "mailto" -> {
                append(":")
                appendUserAndPassword(encodedUser, encodedPassword)
                append(host)
                return@buildString
            }
            "about", "tel", "data" -> {
                append(":").append(host)
                return@buildString
            }
            else -> {
                append("://").append(authority)
                appendFullPath(encodedPath, encodedParameters, trailingQuery)
            }
        }
        if (encodedFragment.isNotEmpty()) append('#').append(encodedFragment)
    }

    /** The string read onto this builder; parts it lacks keep this builder's (a relative reference resolves so). */
    @Suppress("TooGenericExceptionCaught") // any parse failure becomes URLParserException, as Ktor's did; nothing suspends here
    fun takeFrom(urlString: String): URLBuilder {
        if (urlString.isBlank()) return this
        return try {
            takeFromUnsafe(urlString)
        } catch (cause: Throwable) {
            throw URLParserException(urlString, cause)
        }
    }

    fun takeFrom(url: URLBuilder): URLBuilder {
        protocolOrNull = url.protocolOrNull
        host = url.host
        port = url.port
        encodedPathSegments = url.encodedPathSegments
        encodedUser = url.encodedUser
        encodedPassword = url.encodedPassword
        encodedParameters = ParametersBuilder().apply { appendAll(url.encodedParameters) }
        encodedFragment = url.encodedFragment
        trailingQuery = url.trailingQuery
        return this
    }

    fun takeFrom(url: Url): URLBuilder {
        protocolOrNull = url.protocolOrNull
        host = url.host
        port = url.port
        encodedPath = url.encodedPath
        encodedUser = url.encodedUser
        encodedPassword = url.encodedPassword
        encodedParameters = ParametersBuilder().apply { appendAll(parseQueryString(url.encodedQuery, decode = false)) }
        encodedFragment = url.encodedFragment
        trailingQuery = url.trailingQuery
        return this
    }

    private fun takeFromUnsafe(urlString: String): URLBuilder {
        var startIndex = urlString.indexOfFirst { !it.isWhitespace() }
        val endIndex = urlString.indexOfLast { !it.isWhitespace() } + 1
        val schemeLength = findScheme(urlString, startIndex, endIndex)
        if (schemeLength > 0) {
            protocol = URLProtocol.createOrDefault(urlString.substring(startIndex, startIndex + schemeLength))
            startIndex += schemeLength + 1
        }
        if (protocol.name == "data") {
            host = urlString.substring(startIndex, endIndex)
            return this
        }
        val slashCount = count(urlString, startIndex, endIndex, '/')
        startIndex += slashCount
        if (protocol.name == "file") {
            parseFile(urlString, startIndex, endIndex, slashCount)
            return this
        }
        if (protocol.name == "mailto") {
            require(slashCount == 0)
            val delimiter = urlString.indexOf("@", startIndex)
            require(delimiter != -1) { "Invalid mailto url: $urlString, it should contain '@'." }
            encodedUser = urlString.substring(startIndex, delimiter).decodeURLPart().encodeURLParameter()
            host = urlString.substring(delimiter + 1, endIndex)
            return this
        }
        if (protocol.name == "about" || protocol.name == "tel") {
            require(slashCount == 0)
            host = urlString.substring(startIndex, endIndex)
            return this
        }
        if (slashCount >= 2) {
            while (true) {
                val delimiter = urlString.indexOfAny("@/\\?#".toCharArray(), startIndex).takeIf { it > 0 } ?: endIndex
                if (delimiter < endIndex && urlString[delimiter] == '@') {
                    val passwordIndex = urlString.indexOfColonInHostPort(startIndex, delimiter)
                    if (passwordIndex != -1) {
                        encodedUser = urlString.substring(startIndex, passwordIndex)
                        encodedPassword = urlString.substring(passwordIndex + 1, delimiter)
                    } else {
                        encodedUser = urlString.substring(startIndex, delimiter)
                    }
                    startIndex = delimiter + 1
                } else {
                    fillHost(urlString, startIndex, delimiter)
                    startIndex = delimiter
                    break
                }
            }
        }
        if (startIndex >= endIndex) {
            encodedPathSegments = if (urlString[endIndex - 1] == '/') ROOT_PATH else emptyList()
            return this
        }
        val pathEnd = urlString.indexOfAny("?#".toCharArray(), startIndex).takeIf { it >= 0 } ?: endIndex
        if (pathEnd > startIndex) {
            encodedPathSegments = if (slashCount == 0) encodedPathSegments.dropLast(1) else emptyList()
            val encodedPath = urlString.substring(startIndex, pathEnd).encodeURLPath(encodeEncoded = false)
            val basePath = if (encodedPathSegments.size == 1 && encodedPathSegments.first().isEmpty()) emptyList() else encodedPathSegments
            val encodedChunks = if (encodedPath == "/") ROOT_PATH else encodedPath.split('/')
            val relativePath = (if (slashCount == 1) ROOT_PATH else emptyList()) + encodedChunks
            encodedPathSegments = basePath + relativePath
            startIndex = pathEnd
        } else if (slashCount == 0 && encodedPathSegments.isEmpty() && urlString[startIndex] == '?') {
            encodedPathSegments = ROOT_PATH
        } else if (slashCount > 0) {
            encodedPathSegments = emptyList()
        }
        if (startIndex < endIndex && urlString[startIndex] == '?') startIndex = parseQuery(urlString, startIndex, endIndex)
        parseFragment(urlString, startIndex, endIndex)
        return this
    }

    private fun parseFile(urlString: String, startIndex: Int, endIndex: Int, slashCount: Int) {
        val pathStart = when (slashCount) {
            1, 3 -> {
                host = ""
                startIndex
            }
            2 -> {
                val hostEnd = urlString.indexOfAny("/?#".toCharArray(), startIndex).takeIf { it in startIndex until endIndex } ?: endIndex
                host = urlString.substring(startIndex, hostEnd)
                hostEnd
            }
            else -> throw IllegalArgumentException("Invalid file url: $urlString")
        }
        val pathEnd = urlString.indexOfAny("?#".toCharArray(), pathStart).takeIf { it >= 0 } ?: endIndex
        val path = urlString.substring(pathStart, pathEnd).encodeURLPath(encodeEncoded = false)
        encodedPath = if (slashCount == 3) "/$path" else path
        var next = pathEnd
        if (next < endIndex && urlString[next] == '?') next = parseQuery(urlString, next, endIndex)
        parseFragment(urlString, next, endIndex)
    }

    /**
     * The query runs from the `?` to the first `#` or the end. An empty one (`?` at the end, or `?#`) is kept as
     * [trailingQuery], so writing the URL again keeps its `?`.
     */
    private fun parseQuery(urlString: String, startIndex: Int, endIndex: Int): Int {
        val fragmentStart = urlString.indexOf('#', startIndex + 1).takeIf { it in 0 until endIndex } ?: endIndex
        if (startIndex + 1 == fragmentStart) {
            trailingQuery = true
            return fragmentStart
        }
        encodedParameters.appendAll(parseQueryString(urlString.substring(startIndex + 1, fragmentStart), decode = false))
        return fragmentStart
    }

    private fun parseFragment(urlString: String, startIndex: Int, endIndex: Int) {
        if (startIndex < endIndex && urlString[startIndex] == '#') encodedFragment = urlString.substring(startIndex + 1, endIndex)
    }

    private fun fillHost(urlString: String, startIndex: Int, endIndex: Int) {
        val colonIndex = urlString.indexOfColonInHostPort(startIndex, endIndex).takeIf { it > 0 } ?: endIndex
        val hostValue = urlString.substring(startIndex, colonIndex)
        require(hostValue.none { it.isWhitespace() }) { "Host cannot contain whitespace characters: \"$hostValue\"" }
        host = hostValue
        port = if (colonIndex + 1 < endIndex) urlString.substring(colonIndex + 1, endIndex).toInt() else DEFAULT_PORT
    }
}

class URLParserException(urlString: String, cause: Throwable) : IllegalStateException("Fail to parse url: $urlString", cause)

fun URLBuilder(urlString: String): URLBuilder = URLBuilder().takeFrom(urlString)

fun URLBuilder(url: Url): URLBuilder = URLBuilder().takeFrom(url)

/**
 * [reference] (a redirect's Location, a link) resolved against [base] with the query and fragment RFC 3986 gives it:
 * the reference's own, or none. Only a reference that is a fragment alone (or nothing) keeps the base's query. The
 * builder's `takeFrom(String)` keeps Ktor's behaviour (the goldens pin it), which adds the reference's query to the
 * base's and keeps the base's query and fragment under a new path: a redirect to `/next` from `/a?x=1` went to
 * `/next?x=1`. Every resolution against a base goes through here (UrlReferenceArchitectureTest).
 */
fun resolveUrlReference(base: String, reference: String): URLBuilder {
    val trimmed = reference.trim()
    val builder = URLBuilder(base)
    if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
        builder.encodedParameters = ParametersBuilder()
        builder.trailingQuery = false
    }
    builder.encodedFragment = ""
    return builder.takeFrom(trimmed)
}

fun Url(urlString: String): Url = URLBuilder(urlString).build()

/** A parsed URL; [toString] is the string as the builder wrote it, the encoded parts are read back from it. */
class Url internal constructor(
    val protocolOrNull: URLProtocol?,
    val host: String,
    val specifiedPort: Int,
    val rawSegments: List<String>,
    val parameters: Parameters,
    val fragment: String,
    val user: String?,
    val password: String?,
    val trailingQuery: Boolean,
    private val urlString: String,
) {
    init {
        require(specifiedPort in 0..65535) { "Port must be between 0 and 65535, or $DEFAULT_PORT if not set. Provided: $specifiedPort" }
    }

    val protocol: URLProtocol = protocolOrNull ?: URLProtocol.HTTP
    val port: Int get() = specifiedPort.takeUnless { it == DEFAULT_PORT } ?: protocol.defaultPort

    val segments: List<String>
        get() {
            if (rawSegments.isEmpty()) return emptyList()
            val start = if (rawSegments.first().isEmpty() && rawSegments.size > 1) 1 else 0
            val end = if (rawSegments.last().isEmpty()) rawSegments.lastIndex else rawSegments.lastIndex + 1
            return rawSegments.subList(start, end)
        }

    val encodedPath: String by lazy {
        if (rawSegments.isEmpty()) return@lazy ""
        val pathStart = urlString.indexOf('/', protocol.name.length + 3)
        if (pathStart == -1) return@lazy ""
        val pathEnd = urlString.indexOfAny(charArrayOf('?', '#'), pathStart)
        if (pathEnd == -1) urlString.substring(pathStart) else urlString.substring(pathStart, pathEnd)
    }

    /** The text between the `?` and the first `#`; a `?` inside the fragment is the fragment's, never a query. */
    val encodedQuery: String by lazy {
        val fragmentStart = urlString.indexOf('#').takeIf { it >= 0 } ?: urlString.length
        val queryStart = urlString.indexOf('?') + 1
        if (queryStart == 0 || queryStart > fragmentStart) return@lazy ""
        urlString.substring(queryStart, fragmentStart)
    }

    val encodedUser: String? by lazy {
        if (user == null) return@lazy null
        if (user.isEmpty()) return@lazy ""
        val start = protocol.name.length + 3
        urlString.substring(start, urlString.indexOfAny(charArrayOf(':', '@'), start))
    }

    val encodedPassword: String? by lazy {
        if (password == null) return@lazy null
        if (password.isEmpty()) return@lazy ""
        urlString.substring(urlString.indexOf(':', protocol.name.length + 3) + 1, urlString.indexOf('@'))
    }

    val encodedFragment: String by lazy {
        val start = urlString.indexOf('#') + 1
        if (start == 0) "" else urlString.substring(start)
    }

    override fun toString(): String = urlString
    override fun equals(other: Any?): Boolean = other is Url && urlString == other.urlString
    override fun hashCode(): Int = urlString.hashCode()
}

private fun StringBuilder.appendUserAndPassword(encodedUser: String?, encodedPassword: String?) {
    if (encodedUser == null) return
    append(encodedUser)
    if (encodedPassword != null) append(':').append(encodedPassword)
    append("@")
}

private fun StringBuilder.appendFullPath(encodedPath: String, encodedQuery: Parameters, trailingQuery: Boolean) {
    if (encodedPath.isNotBlank() && !encodedPath.startsWith("/")) append('/')
    append(encodedPath)
    if (!encodedQuery.isEmpty() || trailingQuery) append("?")
    encodedQuery.entries()
        .flatMap { (key, values) -> if (values.isEmpty()) listOf(key to null) else values.map { key to it } }
        .joinTo(this, "&") { (key, value) -> if (value == null) key else "$key=$value" }
}

private fun findScheme(urlString: String, startIndex: Int, endIndex: Int): Int {
    var current = startIndex
    var incorrectSchemePosition = -1
    val firstChar = urlString[current]
    if (firstChar !in 'a'..'z' && firstChar !in 'A'..'Z') incorrectSchemePosition = current
    while (current < endIndex) {
        val char = urlString[current]
        if (char == ':') {
            if (incorrectSchemePosition != -1) throw IllegalArgumentException("Illegal character in scheme at position $incorrectSchemePosition")
            return current - startIndex
        }
        if (char == '/' || char == '?' || char == '#') return -1
        if (incorrectSchemePosition == -1 && char !in 'a'..'z' && char !in 'A'..'Z' && char !in '0'..'9' && char != '.' && char != '+' && char != '-') {
            incorrectSchemePosition = current
        }
        ++current
    }
    return -1
}

private fun count(urlString: String, startIndex: Int, endIndex: Int, char: Char): Int {
    var result = 0
    while (startIndex + result < endIndex && urlString[startIndex + result] == char) result++
    return result
}

private fun String.indexOfColonInHostPort(startIndex: Int, endIndex: Int): Int {
    var skip = false
    for (index in startIndex until endIndex) {
        when (this[index]) {
            '[' -> skip = true
            ']' -> skip = false
            ':' -> if (!skip) return index
        }
    }
    return -1
}
