package com.valoser.futacha.shared.util

/**
 * Makes a value that loads native code once, keeping it when it was made and nothing when the making failed: the next
 * call tries again. An `object` that loaded its library in its initializer was broken for the life of the process by one
 * failure (the class's initializer is never run again: every later use is a NoClassDefFoundError), also once the library
 * could be loaded (the AI feature module installed by Play into the running app). No lock is held while it loads:
 * two first calls may both make it, which loading a library and ONNX Runtime's environment (one per process) allow.
 * Every native load of the app goes through here (NativeLoadArchitectureTest).
 */
class NativeOnce<T : Any>(private val make: () -> T) {
    @Volatile private var made: T? = null

    fun get(): T = made ?: make().also { made = it }
}
