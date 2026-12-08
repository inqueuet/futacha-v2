/*
 * Derived from Ktor 3.6.2 (ktor-http / ktor-utils), Copyright 2014-2026 JetBrains s.r.o and contributors,
 * licensed under the Apache License, Version 2.0. Modified for Futacha: moved to this package, trimmed to the
 * members the app uses, and made independent of the Ktor runtime. Behaviour is kept identical.
 */

package com.valoser.futacha.shared.network.web

import kotlin.jvm.JvmField

/**
 * Represents an HTTP method (verb)
 *
 *
 * @property value contains method name
 */
public data class HttpMethod(val value: String) {
    override fun toString(): String = value

    // TODO: remove deprecated getters in the next major release.
    @Suppress("KDocMissingDocumentation")
    public companion object {
        @JvmField
        public val Get: HttpMethod = HttpMethod("GET")

        @JvmField
        public val Post: HttpMethod = HttpMethod("POST")

        @JvmField
        public val Put: HttpMethod = HttpMethod("PUT")

        // https://tools.ietf.org/html/rfc5789
        @JvmField
        public val Patch: HttpMethod = HttpMethod("PATCH")

        @JvmField
        public val Delete: HttpMethod = HttpMethod("DELETE")

        @JvmField
        public val Head: HttpMethod = HttpMethod("HEAD")

        @JvmField
        public val Options: HttpMethod = HttpMethod("OPTIONS")

        @JvmField
        public val Trace: HttpMethod = HttpMethod("TRACE")

        @JvmField
        public val Query: HttpMethod = HttpMethod("QUERY")

        /**
         * Parse HTTP method by [method] string
         *
         */
        public fun parse(method: String): HttpMethod {
            return when (method) {
                Get.value -> Get
                Post.value -> Post
                Put.value -> Put
                Patch.value -> Patch
                Trace.value -> Trace
                Delete.value -> Delete
                Head.value -> Head
                Query.value -> Query
                Options.value -> Options
                else -> HttpMethod(method)
            }
        }

        /**
         * A list of default HTTP methods
         *
         */
        @JvmField
        public val DefaultMethods: List<HttpMethod> = listOf(Get, Post, Put, Patch, Delete, Head, Options)
    }
}

private val REQUESTS_WITHOUT_BODY = setOf(
    HttpMethod.Get,
    HttpMethod.Head,
    HttpMethod.Options,
    HttpMethod.Trace,
)

/**
 * Returns `true` if this request method can have a request body.
 *
 */
public val HttpMethod.supportsRequestBody: Boolean
    get() = this !in REQUESTS_WITHOUT_BODY
