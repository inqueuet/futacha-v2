package com.valoser.futacha.shared.util

import okio.ByteString.Companion.toByteString

/** Lowercase hex, two digits per byte (Phase 14 stage 4, 11-S6: one function for the hand-written ones). */
internal fun ByteArray.lowerHex(): String = toByteString().hex()
