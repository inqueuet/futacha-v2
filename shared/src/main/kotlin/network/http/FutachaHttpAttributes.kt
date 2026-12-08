package com.valoser.futacha.shared.network.http

import java.util.Collections
import java.util.WeakHashMap

/**
 * Values bound to one [FutachaHttp] instance, by identity (10-7c). They take the place of the Ktor client's
 * attributes, which the app used to bind the shared original-media source and the posting browser to the client the
 * screens hold. A binding does not keep the port alive.
 */
class FutachaHttpAttributeKey<T : Any>(val name: String) {
    override fun toString(): String = "FutachaHttpAttributeKey($name)"
}

private val attributes: MutableMap<FutachaHttp, MutableMap<FutachaHttpAttributeKey<*>, Any>> =
    Collections.synchronizedMap(WeakHashMap())

fun <T : Any> FutachaHttp.putAttribute(key: FutachaHttpAttributeKey<T>, value: T) {
    synchronized(attributes) { attributes.getOrPut(this) { HashMap() }[key] = value }
}

@Suppress("UNCHECKED_CAST")
fun <T : Any> FutachaHttp.attributeOrNull(key: FutachaHttpAttributeKey<T>): T? =
    synchronized(attributes) { attributes[this]?.get(key) as T? }
