package com.valoser.futacha.shared.util

import androidx.compose.runtime.Stable
import kotlin.reflect.KProperty

/**
 * A live view of a variable owned by another function. When a long Composable or function is split, the part that
 * moves out reads and writes the caller's `var` through this, exactly as it did when it captured the variable
 * (`var page by pageRef`): every read sees the current value and every write goes back to the owner.
 *
 * Two refs are equal when they hold the same two lambdas. Compose remembers a lambda while what it captures stays the
 * same, so a ref built again in the next recomposition is equal to the last one and the part it is passed to can be
 * skipped, as the code could be before it moved out (stage 7: building a new ref every time added recompositions).
 */
@Stable
internal class StateRef<T>(
    private val read: () -> T,
    private val write: (T) -> Unit = { error("read-only StateRef") },
) {
    operator fun getValue(thisRef: Any?, property: KProperty<*>): T = read()

    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: T) = write(value)

    override fun equals(other: Any?): Boolean = other is StateRef<*> && other.read === read && other.write === write

    override fun hashCode(): Int = 31 * System.identityHashCode(read) + System.identityHashCode(write)
}
