package com.valoser.futacha.shared.util

/*
 * FNV-1a 64 (Phase 14 stage 4, 11-S6: one place for the seven hand-written ones). Their values are kept on the
 * device (tab keys, file names, image-hash keys, migration marks); Fnv1aOutputPinTest holds them.
 */

private const val FNV64_OFFSET_BASIS = 0xcbf29ce484222325UL
private const val FNV64_PRIME = 0x100000001b3UL

/**
 * The start the UTF-16 hashes have always used: [FNV64_OFFSET_BASIS] written in decimal with its last digit lost
 * (1469598103934665603, not 14695981039346656037). What they stored depends on it.
 */
private const val FNV64_UTF16_START = 1469598103934665603UL

/** Standard FNV-1a 64 of [bytes]. */
internal fun fnv1a64(bytes: ByteArray): ULong {
    var hash = FNV64_OFFSET_BASIS
    for (byte in bytes) hash = (hash xor byte.toUByte().toULong()) * FNV64_PRIME
    return hash
}

/** FNV-1a 64 over the UTF-16 code units of [value], from [FNV64_UTF16_START]. */
internal fun fnv1a64OfUtf16Units(value: String): ULong {
    var hash = FNV64_UTF16_START
    for (unit in value) hash = (hash xor unit.code.toULong()) * FNV64_PRIME
    return hash
}

/** 16 lowercase hex digits. */
internal fun ULong.hex16(): String = toString(16).padStart(16, '0')
