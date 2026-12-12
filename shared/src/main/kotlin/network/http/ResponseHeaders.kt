package com.valoser.futacha.shared.network.http

import java.util.TreeMap

/**
 * Phase 14 11-D1c: a copy of response headers kept after the body is read (the OpenAI usage counters), in place of
 * Ktor's `Headers`. As there: names compare without case, values stay in order, and [get] is the first value.
 */
class ResponseHeaders private constructor(private val map: TreeMap<String, List<String>>) {
    operator fun get(name: String): String? = map[name]?.firstOrNull()

    fun getAll(name: String): List<String>? = map[name]

    fun entries(): Set<Map.Entry<String, List<String>>> = map.entries

    companion object {
        val Empty = ResponseHeaders(TreeMap(String.CASE_INSENSITIVE_ORDER))

        /** Every value of every name, as `Headers.build { names.forEach { appendAll(it, values(it)) } }` collected them. */
        fun of(view: HttpHeadersView): ResponseHeaders = build { view.names.forEach { name -> add(name, view.values(name)) } }

        internal fun build(block: TreeMap<String, List<String>>.() -> Unit): ResponseHeaders =
            ResponseHeaders(TreeMap<String, List<String>>(String.CASE_INSENSITIVE_ORDER).apply(block))

        private fun TreeMap<String, List<String>>.add(name: String, values: List<String>) {
            merge(name, values) { old, new -> old + new }
        }
    }
}

fun headersOf(): ResponseHeaders = ResponseHeaders.Empty

fun headersOf(name: String, value: String): ResponseHeaders = ResponseHeaders.build { put(name, listOf(value)) }

fun headersOf(vararg pairs: Pair<String, List<String>>): ResponseHeaders = ResponseHeaders.build { pairs.forEach { (name, values) -> put(name, values) } }
