package com.valoser.futacha.shared.util

internal fun String.codeUnitLengthAt(index: Int): Int {
    if (index !in indices) return 1
    val first = this[index]
    if (!first.isHighSurrogateCodeUnit()) return 1
    if (index + 1 >= length) return 1
    return if (this[index + 1].isLowSurrogateCodeUnit()) 2 else 1
}

internal fun Char.isHighSurrogateCodeUnit(): Boolean = this in '\uD800'..'\uDBFF'

internal fun Char.isLowSurrogateCodeUnit(): Boolean = this in '\uDC00'..'\uDFFF'
