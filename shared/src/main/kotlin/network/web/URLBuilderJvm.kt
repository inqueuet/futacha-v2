/*
 * Derived from Ktor 3.6.2 (ktor-http / ktor-utils), Copyright 2014-2026 JetBrains s.r.o and contributors,
 * licensed under the Apache License, Version 2.0. Modified for Futacha: moved to this package, trimmed to the
 * members the app uses, and made independent of the Ktor runtime. Behaviour is kept identical.
 */

package com.valoser.futacha.shared.network.web

import java.net.*

/**
 * Construct [Url] from [String]
 *
 */
public operator fun Url.Companion.invoke(fullUrl: String): Url = URLBuilder().apply {
    takeFrom(URI(fullUrl))
}.build()

/**
 * Hostname of current origin.
 *
 * It uses "localhost" for all platforms except js.
 *
 */
public val URLBuilder.Companion.origin: String get() = "http://localhost"
