/*
 * Derived from Ktor 3.6.2 (ktor-http / ktor-utils), Copyright 2014-2026 JetBrains s.r.o and contributors,
 * licensed under the Apache License, Version 2.0. Modified for Futacha: moved to this package, trimmed to the
 * members the app uses, and made independent of the Ktor runtime. Behaviour is kept identical.
 */

package com.valoser.futacha.shared.network.web


/**
 * Represents URL protocol
 *
 *
 * @property name of protocol (schema)
 * @property defaultPort default port for protocol or `-1` if not known
 */
public data class URLProtocol(val name: String, val defaultPort: Int) {
    init {
        // Ktor's own Char.isLowerCase (io.ktor.util): unchanged by lowercasing, so '.', '-', '+' and digits pass
        // (the stdlib isLowerCase rejects them, and "com.valoser.futacha" would not parse).
        require(name.all { it.lowercaseChar() == it }) { "All characters should be lower case" }
    }

    public companion object {
        /**
         * HTTP with port 80
         *
         */
        public val HTTP: URLProtocol = URLProtocol("http", 80)

        /**
         * secure HTTPS with port 443
         *
         */
        public val HTTPS: URLProtocol = URLProtocol("https", 443)

        /**
         * Web socket over HTTP on port 80
         *
         */
        public val WS: URLProtocol = URLProtocol("ws", 80)

        /**
         * Web socket over secure HTTPS on port 443
         *
         */
        public val WSS: URLProtocol = URLProtocol("wss", 443)

        /**
         * Socks proxy url protocol.
         *
         */
        public val SOCKS: URLProtocol = URLProtocol("socks", 1080)

        /**
         * Protocols by names map
         *
         */
        public val byName: Map<String, URLProtocol> = listOf(HTTP, HTTPS, WS, WSS, SOCKS).associateBy { it.name }

        /**
         * Create an instance by [name] or use already existing instance
         *
         */
        public fun createOrDefault(name: String): URLProtocol = name.toLowerCasePreservingASCIIRules().let {
            byName[it] ?: URLProtocol(it, DEFAULT_PORT)
        }
    }
}

/**
 * Check if the protocol is websocket
 *
 */
public fun URLProtocol.isWebsocket(): Boolean = name == "ws" || name == "wss"

/**
 * Check if the protocol is secure
 *
 */
public fun URLProtocol.isSecure(): Boolean = name == "https" || name == "wss"
