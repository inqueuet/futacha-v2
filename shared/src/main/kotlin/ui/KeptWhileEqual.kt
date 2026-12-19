package com.valoser.futacha.shared.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * The value given before, while [value] equals it.
 *
 * A list made again with the same content (a key that changes nothing shown, as the dropped threads loading as none) is
 * a new object, and every child that takes it composes again. Passing it through this keeps the object the children
 * already have. Only a new object is compared, so an unchanged one costs nothing.
 */
@Composable
internal fun <T> keptWhileEqual(value: T): T {
    val held = remember { HeldValue(value) }
    if (held.value !== value && held.value != value) held.value = value
    return held.value
}

private class HeldValue<T>(var value: T)
